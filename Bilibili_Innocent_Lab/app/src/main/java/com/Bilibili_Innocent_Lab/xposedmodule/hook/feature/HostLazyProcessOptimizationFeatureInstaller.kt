// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.webkit.WebSettings
import android.webkit.WebView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.HostPerfOptimizationAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.HostPerfOptimizationPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostLazyProcessPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ReflectAccess
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.getPackageInfoOrNull
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.makeAccessible
import io.github.jichuo1.meguviz.android.extensions.AndroidVersion
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 宿主子进程懒启动优化（零功能损失）：
 * 消除主进程冷启动后在用户尚未触达任何相关页面时，提前拉起 `:web`、`:download` 与
 * Chromium 沙箱进程造成的内存（~1.4 GB PSS）、线程数（~230+）与冷启动 CPU 争抢：
 *
 * 1. `:web` 与主进程 WebView 沙箱按需启动：
 *    - 拦截 `PreheatMiniRuntimeXKt.preheatMiniRuntimeX`（等价于官方 `delay_ms < 0` 开关）；
 *    - 拦截 `ContextImpl.startService` / `bindService` 对纯预热服务 `SmallAppService`、
 *      `MallPreloadService` 与 `NeulService` 的冷启动拉起（真实打开会员购/小程序/WebView 仍按需正常启动 `:web`）；
 *    - 拦截 `WebSettings.getDefaultUserAgent(Context)`：冷启动期间广告/诊断路径仅需 UA 字符串，
 *      改为轻量构造等价的 Android WebView UA，避免触发 Chromium 浏览器内核初始化、16 条后台线程
 *      与 `SandboxedProcessService0:0`（保留 `CookieManager` 同步以保障 WebView 登录态，真实打开网页仍按需启动）。
 * 2. `:download` 进程按需启动：
 *    - `KDownloadService`：跳过 `provideIDownloader` 中的冷启动预绑定，保留 `enqueue()` 的按需懒绑定；
 *    - `VideoDownloadServiceV2`：保留本地 `DataStorageWrapper` 初始化，跳过 `init$1` 的冷启动预绑定与
 *      空队列 `autoResumeOrPause`，真实离线缓存操作通过 `checkBind()` 按需拉起 `:download`；
 *    - `DownloadService` / `FileDownloadServiceV2`：跳过游戏中心冷启动预绑与自动恢复巡检，保留真实下载入口；
 *    - `ADDownloadService`：跳过广告 APK 下载器的冷启动预绑、`updateMaxTask` 与信息流广告卡曝光
 *      被动 `GAdDownload.init` 的服务拉起（保留本地已安装校验与显式点击下载入口）；
 *    - `StorageProvider`：主进程冷启动约 9 秒后通过 `ContentResolver.query` 查询 `"primary"` 存储路径，
 *      会触发 AMS 拉起整个 `:download` 进程并立即空置（`cch-empty`）；改为在主进程懒创建同款
 *      `StorageProvider` 实例就地提供完全等价的 `query`/`update`，零跨进程拉起且不损任何存储功能。
 * 3. `:widgetProvider` 进程按需启动：
 *    - 拦截主进程发向 `:widgetProvider` 桌面小组件的自发广播（如点击底栏 `TabHost` 触发的
 *      `UpCardAppWidget` `MANUAL_CLICK`）：实时通过 `AppWidgetManager.getAppWidgetIds` 查询桌面实例，
 *      桌面 0 个对应小组件时跳过广播，有任意实例或显式添加动作时完全放行。
 */
internal class HostLazyProcessOptimizationFeatureInstaller(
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
    private var preGameAndTriInstalled = false
    private var gameDownloadClientInstalled = false
    private val adaptedReported = AtomicBoolean(false)
    private val gameDownloadLogged = AtomicBoolean(false)

    private val videoDownloadInitDepth = object : ThreadLocal<Int>() {
        override fun initialValue(): Int = 0
    }
    private val passiveAdDownloadInitDepth = object : ThreadLocal<Int>() {
        override fun initialValue(): Int = 0
    }
    private val storageProviderLock = Any()
    @Volatile
    private var localStorageProvider: ContentProvider? = null
    @Volatile
    private var localStorageProviderFailed = false
    @Volatile
    private var cachedLightweightWebViewUa: String? = null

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
        if (environment.processName != TARGET_PACKAGE) {
            requiresAdaptationRetry = false
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader ?: run {
            requiresAdaptationRetry = false
            return FeatureInstallResult.Skipped("missing-class-loader")
        }
        val points = hostPerfOptProvider()
        runLazyInstallPasses(environment, loader, points)
        requiresAdaptationRetry = hasPendingAdaptedLazyFamilies(loader)

        val installed = installedGroups.size
        if (installed == 0) {
            environment.reportStatus(CHANNEL_STATUS, if (requiresAdaptationRetry) "pending-adapt" else "not-applicable-host")
            return FeatureInstallResult.Skipped(if (requiresAdaptationRetry) "missing-adapter-point" else "not-applicable-host")
        }
        if (adaptedReported.compareAndSet(false, true)) {
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        }
        environment.reportStatus(CHANNEL_STATUS, "installed:$installed")
        environment.logInfo("host_lazy_proc_opt_ok_$installed", "[BIL] 宿主子进程懒启动优化已安装: hooks=$installed")
        return FeatureInstallResult.Installed(installed, complete = installed == 9 && !requiresAdaptationRetry)
    }

    private fun runLazyInstallPasses(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?
    ) {
        for (group in LAZY_GROUPS) {
            if (group in installedGroups && group != GROUP_GAME_DOWNLOAD) continue
            val ok = when (group) {
                GROUP_PREHEAT -> installPreheatMiniRuntimeCut(environment, loader)
                GROUP_PREWARM_WEB -> installPrewarmWebServiceCut(environment, loader)
                GROUP_WEBVIEW_UA -> installWebSettingsDefaultUaFastPath(environment)
                GROUP_KDOWNLOADER -> installKDownloaderLazyBind(environment, loader, points)
                GROUP_VIDEO_DOWNLOAD -> installVideoDownloadLazyInit(environment, loader)
                GROUP_GAME_DOWNLOAD -> installGameDownloadLazyInit(environment, loader, points)
                GROUP_AD_APK_DOWNLOAD -> installAdApkDownloadLazyInit(environment, loader, points)
                GROUP_STORAGE_PROVIDER -> installStorageProviderInProcess(environment, loader)
                GROUP_WIDGET_BROADCAST -> installUnusedWidgetBroadcastCut(environment)
                else -> false
            }
            if (ok) installedGroups += group
        }
    }

    private fun hasPendingAdaptedLazyFamilies(loader: ClassLoader): Boolean {
        if (adaptationFinished) return false
        for (family in HostPerfOptimizationAdapter.lazyProcessFamilies) {
            val alreadyDone = when (family) {
                HostPerfOptimizationAdapter.Family.KDOWNLOADER_PROVIDER -> GROUP_KDOWNLOADER in installedGroups
                HostPerfOptimizationAdapter.Family.GAME_DOWNLOAD_CLIENT -> gameDownloadClientInstalled
                HostPerfOptimizationAdapter.Family.AD_APK_DOWNLOAD_HELPER -> GROUP_AD_APK_DOWNLOAD in installedGroups
                else -> true
            }
            if (!alreadyDone && HostPerfOptimizationAdapter.applicable(loader, family)) {
                return true
            }
        }
        return false
    }

    private fun installPreheatMiniRuntimeCut(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        val preheatClass = KavaMemberLookup.classOrNull(loader, PREHEAT_MINI_RUNTIME_CLASS) ?: return false
        val method = KavaMemberLookup.declaredMethods(preheatClass, makeAccessible = true) {
            it.isStatic && it.name == "preheatMiniRuntimeX" && it.parameterCount == 2
        }.singleOrNull() ?: return false

        val logged = AtomicBoolean(false)
        return runCatching {
            environment.registrar.exact(
                "$ID.preheat_mini_runtime_x",
                method.declaringClass,
                method.name,
                *method.parameterTypes
            ) {
                before {
                    result = null
                    if (logged.compareAndSet(false, true)) {
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                        environment.logInfo("host_lazy_preheat_miniruntime", "[BIL] 已跳过冷启动 MiniRuntimeX 预热")
                    }
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_lazy_preheat_miniruntime_err", "[BIL] MiniRuntimeX 预热拦截注册失败: $throwable")
        }.isSuccess
    }

    private fun installPrewarmWebServiceCut(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        val contextImplClass = KavaMemberLookup.classOrNull(loader, CONTEXT_IMPL_CLASS) ?: return false
        val startService = KavaMemberLookup.methodOrNull(contextImplClass, "startService", Intent::class.java)
            ?.takeIf { !it.isStatic && it.makeAccessible() } ?: return false
        val bindService = KavaMemberLookup.methodOrNull(
            contextImplClass,
            "bindService",
            Intent::class.java,
            ServiceConnection::class.java,
            Int::class.javaPrimitiveType!!
        )?.takeIf { !it.isStatic && it.makeAccessible() }

        val webLogged = AtomicBoolean(false)
        val vdlLogged = AtomicBoolean(false)
        val adPassiveLogged = AtomicBoolean(false)
        return runCatching {
            environment.registrar.exact(
                "$ID.context_start_service",
                startService.declaringClass,
                startService.name,
                Intent::class.java
            ) {
                before {
                    val intent = argOrNull(0) as? Intent ?: return@before
                    val componentName = intent.component?.className
                    if (HostLazyProcessPolicy.shouldSkipPrewarmWebService(componentName, intent.action)) {
                        result = intent.component
                        if (webLogged.compareAndSet(false, true)) {
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                            environment.logInfo(
                                "host_lazy_web_service_cut",
                                "[BIL] 已拦截冷启动 :web 预热服务: $componentName"
                            )
                        }
                        return@before
                    }
                    if (HostLazyProcessPolicy.shouldSkipColdStartVideoDownloadService(
                            componentName,
                            (videoDownloadInitDepth.get() ?: 0) > 0
                        )
                    ) {
                        result = intent.component
                        if (vdlLogged.compareAndSet(false, true)) {
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                            environment.logInfo(
                                "host_lazy_vdl_start_cut",
                                "[BIL] 已延迟冷启动 VideoDownloadServiceV2 预拉起"
                            )
                        }
                        return@before
                    }
                    if (HostLazyProcessPolicy.shouldSkipPassiveAdDownloadService(
                            componentName,
                            (passiveAdDownloadInitDepth.get() ?: 0) > 0
                        )
                    ) {
                        result = intent.component
                        if (adPassiveLogged.compareAndSet(false, true)) {
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                            environment.logInfo(
                                "host_lazy_ad_passive_start_cut",
                                "[BIL] 已延迟信息流广告卡曝光触发的 ADDownloadService 预拉起"
                            )
                        }
                        return@before
                    }
                }
            }
            if (bindService != null) {
                environment.registrar.exact(
                    "$ID.context_bind_service",
                    bindService.declaringClass,
                    bindService.name,
                    Intent::class.java,
                    ServiceConnection::class.java,
                    Int::class.javaPrimitiveType!!
                ) {
                    before {
                        val intent = argOrNull(0) as? Intent ?: return@before
                        val componentName = intent.component?.className
                        if (HostLazyProcessPolicy.shouldSkipPrewarmWebService(componentName, intent.action)) {
                            result = false
                            if (webLogged.compareAndSet(false, true)) {
                                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                                environment.logInfo(
                                    "host_lazy_web_service_cut",
                                    "[BIL] 已拦截冷启动 :web 预热绑定: $componentName"
                                )
                            }
                            return@before
                        }
                        if (HostLazyProcessPolicy.shouldSkipColdStartVideoDownloadService(
                                componentName,
                                (videoDownloadInitDepth.get() ?: 0) > 0
                            )
                        ) {
                            result = false
                            if (vdlLogged.compareAndSet(false, true)) {
                                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                                environment.logInfo(
                                    "host_lazy_vdl_bind_cut",
                                    "[BIL] 已延迟冷启动 VideoDownloadServiceV2 预绑定"
                                )
                            }
                            return@before
                        }
                        if (HostLazyProcessPolicy.shouldSkipPassiveAdDownloadService(
                                componentName,
                                (passiveAdDownloadInitDepth.get() ?: 0) > 0
                            )
                        ) {
                            result = false
                            if (adPassiveLogged.compareAndSet(false, true)) {
                                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                                environment.logInfo(
                                    "host_lazy_ad_passive_bind_cut",
                                    "[BIL] 已延迟信息流广告卡曝光触发的 ADDownloadService 预绑定"
                                )
                            }
                            return@before
                        }
                    }
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_lazy_context_service_err", "[BIL] 预热服务拦截注册失败: $throwable")
        }.isSuccess
    }

    private fun installWebSettingsDefaultUaFastPath(environment: HookEnvironment): Boolean {
        val method = KavaMemberLookup.methodOrNull(
            WebSettings::class.java,
            "getDefaultUserAgent",
            Context::class.java
        )?.takeIf { it.isStatic && it.makeAccessible() } ?: return false

        val logged = AtomicBoolean(false)
        return runCatching {
            environment.registrar.exact(
                "$ID.websettings_default_ua",
                method.declaringClass,
                method.name,
                Context::class.java
            ) {
                before {
                    val context = argOrNull(0) as? Context ?: ReflectAccess.currentApplication()
                    val ua = resolveLightweightWebViewUa(context)
                    result = ua
                    if (logged.compareAndSet(false, true)) {
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                        environment.logInfo(
                            "host_lazy_webview_ua",
                            "[BIL] 已用轻量 UA 替代冷启动 WebSettings.getDefaultUserAgent，避免提前加载 Chromium WebView"
                        )
                    }
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_lazy_webview_ua_err", "[BIL] WebSettings.getDefaultUserAgent 轻量替代注册失败: $throwable")
        }.isSuccess
    }

    private fun resolveLightweightWebViewUa(context: Context?): String {
        cachedLightweightWebViewUa?.let { return it }
        val versionName = resolveInstalledWebViewVersion(context)
        val built = HostLazyProcessPolicy.buildLightweightWebViewUserAgent(
            androidRelease = Build.VERSION.RELEASE,
            deviceModel = Build.MODEL,
            buildId = Build.ID,
            webViewVersionName = versionName
        )
        cachedLightweightWebViewUa = built
        return built
    }

    private fun resolveInstalledWebViewVersion(context: Context?): String? {
        val current = runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull()
        if (!current.isNullOrBlank()) return current
        val pm = context?.packageManager ?: return null
        for (pkg in WEBVIEW_PACKAGE_CANDIDATES) {
            val version = pm.getPackageInfoOrNull(pkg)?.versionName
            if (!version.isNullOrBlank()) return version
        }
        return null
    }

    private class KDownloaderFeatureAccessor(
        private val instanceField: Field,
        private val getter: Method
    ) {
        fun readEnableKmp(): Boolean? = runCatching {
            val instance = instanceField.get(null) ?: return@runCatching null
            getter.invoke(instance) as? Boolean
        }.getOrNull()
    }

    private fun installKDownloaderLazyBind(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?
    ): Boolean {
        val providerClass = HostPerfOptimizationAdapter.resolveClass(
            loader,
            HostPerfOptimizationAdapter.Family.KDOWNLOADER_PROVIDER,
            points
        ) ?: return false
        val iDownloaderClass = KavaMemberLookup.classOrNull(
            loader,
            HostPerfOptimizationAdapter.KDOWNLOADER_INTERFACE
        ) ?: return false
        val method = HostPerfOptimizationAdapter.findProvideIDownloaderMethod(providerClass, iDownloaderClass)
            ?: return false

        val isTwoParam = method.parameterCount == 2
        val featureAccessor = if (isTwoParam) resolveKDownloaderFeatureAccessor(loader) else null
        if (isTwoParam && featureAccessor == null) return false

        val logged = AtomicBoolean(false)
        return runCatching {
            environment.registrar.exact(
                "$ID.kdownloader_provide_${method.parameterCount}",
                method.declaringClass,
                method.name,
                *method.parameterTypes
            ) {
                before {
                    val primary = argOrNull(0) ?: return@before
                    val chosen = if (!isTwoParam) {
                        primary
                    } else {
                        val fallback = argOrNull(1)
                        val enableKmp = featureAccessor?.readEnableKmp() ?: return@before
                        if (enableKmp || fallback == null) primary else fallback
                    }
                    result = chosen
                    if (logged.compareAndSet(false, true)) {
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                        environment.logInfo("host_lazy_kdownloader", "[BIL] 已延迟冷启动 KDownloadService 预绑定")
                    }
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_lazy_kdownloader_err", "[BIL] KDownloadService 懒绑定注册失败: $throwable")
        }.isSuccess
    }

    private fun resolveKDownloaderFeatureAccessor(loader: ClassLoader): KDownloaderFeatureAccessor? {
        val featureClass = KavaMemberLookup.classOrNull(
            loader,
            HostPerfOptimizationAdapter.KDOWNLOADER_FEATURE
        ) ?: return null
        val instanceField = KavaMemberLookup.fieldOrNull(featureClass, "INSTANCE")
            ?.takeIf { it.isStatic && it.makeAccessible() } ?: return null
        val getter = KavaMemberLookup.declaredMethods(featureClass, makeAccessible = true) {
            !it.isStatic &&
                it.name == "getEnableKmpDownloader" &&
                it.parameterCount == 0 &&
                it.returnType == Boolean::class.javaPrimitiveType
        }.singleOrNull() ?: return null
        return KDownloaderFeatureAccessor(instanceField, getter)
    }

    private fun installVideoDownloadLazyInit(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        val initLambdaClass = KavaMemberLookup.classOrNull(loader, VIDEO_DOWNLOAD_INIT_LAMBDA_CLASS) ?: return false
        val invokeSuspend = KavaMemberLookup.declaredMethods(initLambdaClass, makeAccessible = true) {
            !it.isStatic && it.name == "invokeSuspend" && it.parameterCount == 1
        }.singleOrNull() ?: return false
        val labelField = KavaMemberLookup.fieldOrNull(initLambdaClass, "label")
            ?.takeIf { !it.isStatic && it.type == Int::class.javaPrimitiveType && it.makeAccessible() }
            ?: return false
        val hostUnit = resolveHostKotlinUnit(loader) ?: return false

        val logged = AtomicBoolean(false)
        val mainOk = runCatching {
            environment.registrar.exact(
                "$ID.video_download_init_suspend",
                invokeSuspend.declaringClass,
                invokeSuspend.name,
                *invokeSuspend.parameterTypes
            ) {
                before {
                    val lambda = instance ?: return@before
                    val label = runCatching { labelField.getInt(lambda) }.getOrDefault(-1)
                    if (HostLazyProcessPolicy.shouldShortCircuitVideoDownloadInitResume(
                            label = label,
                            resumeOutcomeClassName = argOrNull(0)?.javaClass?.name
                        )
                    ) {
                        result = hostUnit
                        if (logged.compareAndSet(false, true)) {
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                            environment.logInfo("host_lazy_vdl_init", "[BIL] 已延迟冷启动 VideoDownloadClientV2 服务预绑定")
                        }
                        return@before
                    }
                    if (label == 0) {
                        videoDownloadInitDepth.set((videoDownloadInitDepth.get() ?: 0) + 1)
                    }
                }
                after {
                    val depth = videoDownloadInitDepth.get() ?: 0
                    if (depth > 0) {
                        videoDownloadInitDepth.set(depth - 1)
                    }
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_lazy_vdl_init_err", "[BIL] VideoDownloadClientV2 懒初始化注册失败: $throwable")
        }.isSuccess

        // 若 DataStorageWrapper.n() 在 label==0 同步返回未挂起，也确保紧随其后的 autoResumeOrPause 不触发冷启动绑定。
        // 8.84–8.94 为 FacadeExtKt.a(Continuation)，8.97–9.25 为 a.a(ContinuationImpl)。
        if (mainOk) {
            for (utilsClassName in VIDEO_DOWNLOAD_FACADE_UTILS_CANDIDATES) {
                val utilsClass = KavaMemberLookup.classOrNull(loader, utilsClassName) ?: continue
                val autoResumeMethod = KavaMemberLookup.declaredMethods(utilsClass, makeAccessible = true) {
                    it.isStatic &&
                        it.parameterCount == 1 &&
                        it.returnType == Any::class.java &&
                        it.parameterTypes[0].name.startsWith("kotlin.coroutines.")
                }.singleOrNull() ?: continue
                runCatching {
                    environment.registrar.exact(
                        "$ID.video_download_auto_resume_init_guard",
                        autoResumeMethod.declaringClass,
                        autoResumeMethod.name,
                        *autoResumeMethod.parameterTypes
                    ) {
                        before {
                            if ((videoDownloadInitDepth.get() ?: 0) > 0) {
                                result = hostUnit
                            }
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError("host_lazy_vdl_resume_err", "[BIL] VideoDownload autoResume 保护注册失败: $throwable")
                }
                break
            }
        }
        return mainOk
    }

    private fun installGameDownloadLazyInit(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?
    ): Boolean {
        if (!preGameAndTriInstalled) {
            var hookedTriOrPre = false
            KavaMemberLookup.classOrNull(loader, PRE_GAME_DOWNLOAD_MANAGER_CLASS)?.let { preGameClass ->
                val targetMethods = KavaMemberLookup.declaredMethods(preGameClass, makeAccessible = true) {
                    !it.isStatic &&
                        it.returnType == Void.TYPE &&
                        (
                            (it.parameterCount == 0 && it.name in PRE_GAME_COLD_START_METHODS) ||
                                (it.parameterCount == 1 && it.name == "registerPreResStatus")
                            )
                }
                for (method in targetMethods) {
                    val ok = runCatching {
                        environment.registrar.exact(
                            "$ID.pre_game_${method.name}_${method.parameterCount}",
                            method.declaringClass,
                            method.name,
                            *method.parameterTypes
                        ) {
                            before {
                                result = null
                                if (gameDownloadLogged.compareAndSet(false, true)) {
                                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                                    environment.logInfo(
                                        "host_lazy_game_download",
                                        "[BIL] 已延迟冷启动游戏下载服务预绑定: preGame.${method.name}"
                                    )
                                }
                            }
                        }
                    }.onFailure { throwable ->
                        environment.logError("host_lazy_pre_game_${method.name}_err", "[BIL] PreGameDownloadManagerTri.${method.name} 注册失败: $throwable")
                    }.isSuccess
                    if (ok) hookedTriOrPre = true
                }
            }

            KavaMemberLookup.classOrNull(loader, GAME_DOWNLOAD_MANAGER_TRI_CLASS)?.let { triClass ->
                val isServiceBoundMethod = KavaMemberLookup.declaredMethods(triClass, makeAccessible = true) {
                    !it.isStatic && it.name == "isServiceBound" && it.parameterCount == 0 &&
                        it.returnType == Boolean::class.javaPrimitiveType
                }.singleOrNull()
                val targetMethods = KavaMemberLookup.declaredMethods(triClass, makeAccessible = true) {
                    !it.isStatic &&
                        it.returnType == Void.TYPE &&
                        (
                            (it.parameterCount == 0 && it.name in GAME_TRI_COLD_START_MAINTENANCE_METHODS) ||
                                it.name in GAME_TRI_IF_UNBOUND_SKIP_METHODS
                            )
                }
                for (method in targetMethods) {
                    val onlyWhenUnbound = method.name in GAME_TRI_IF_UNBOUND_SKIP_METHODS
                    val ok = runCatching {
                        environment.registrar.exact(
                            "$ID.game_tri_${method.name}_${method.parameterCount}",
                            method.declaringClass,
                            method.name,
                            *method.parameterTypes
                        ) {
                            before {
                                if (onlyWhenUnbound && isServiceBoundMethod != null) {
                                    val bound = runCatching {
                                        isServiceBoundMethod.invoke(instance) == true
                                    }.getOrDefault(false)
                                    if (bound) return@before
                                }
                                result = null
                                if (gameDownloadLogged.compareAndSet(false, true)) {
                                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                                    environment.logInfo(
                                        "host_lazy_game_download",
                                        "[BIL] 已延迟冷启动游戏下载服务预绑定: ${method.name}"
                                    )
                                }
                            }
                        }
                    }.onFailure { throwable ->
                        environment.logError("host_lazy_game_tri_${method.name}_err", "[BIL] gameTri.${method.name} 注册失败: $throwable")
                    }.isSuccess
                    if (ok) hookedTriOrPre = true
                }
            }
            if (hookedTriOrPre) preGameAndTriInstalled = true
        }

        if (!gameDownloadClientInstalled) {
            HostPerfOptimizationAdapter.resolveClass(
                loader,
                HostPerfOptimizationAdapter.Family.GAME_DOWNLOAD_CLIENT,
                points
            )?.let { gameClientClass ->
                val isServiceBoundMethod = KavaMemberLookup.declaredMethods(gameClientClass, makeAccessible = true) {
                    !it.isStatic && it.name == "isServiceBound" && it.parameterCount == 0 &&
                        it.returnType == Boolean::class.javaPrimitiveType
                }.singleOrNull()
                val targetMethods = KavaMemberLookup.declaredMethods(gameClientClass, makeAccessible = true) {
                    !it.isStatic && it.returnType == Void.TYPE && (
                        (it.name == "bindService" && it.parameterCount == 0) ||
                            (it.name in GAME_COLD_START_MAINTENANCE_METHODS &&
                                it.parameterCount == 1 &&
                                Context::class.java.isAssignableFrom(it.parameterTypes[0])) ||
                            (it.name in GAME_CLIENT_IF_UNBOUND_SKIP_METHODS &&
                                it.parameterCount >= 2 &&
                                Context::class.java.isAssignableFrom(it.parameterTypes[0]))
                        )
                }
                var hookedClient = false
                for (method in targetMethods) {
                    val onlyWhenUnbound = method.name in GAME_CLIENT_IF_UNBOUND_SKIP_METHODS
                    val ok = runCatching {
                        environment.registrar.exact(
                            "$ID.game_download_${method.name}_${method.parameterCount}",
                            method.declaringClass,
                            method.name,
                            *method.parameterTypes
                        ) {
                            before {
                                if (onlyWhenUnbound && isServiceBoundMethod != null) {
                                    val bound = runCatching {
                                        isServiceBoundMethod.invoke(instance) == true
                                    }.getOrDefault(false)
                                    if (bound) return@before
                                }
                                result = null
                                if (gameDownloadLogged.compareAndSet(false, true)) {
                                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                                    environment.logInfo(
                                        "host_lazy_game_download",
                                        "[BIL] 已延迟冷启动游戏下载服务预绑定: ${method.name}"
                                    )
                                }
                            }
                        }
                    }.onFailure { throwable ->
                        environment.logError("host_lazy_game_${method.name}_err", "[BIL] game.${method.name} 注册失败: $throwable")
                    }.isSuccess
                    if (ok) hookedClient = true
                }
                if (hookedClient) gameDownloadClientInstalled = true
            }
        }
        return preGameAndTriInstalled || gameDownloadClientInstalled
    }

    private fun installAdApkDownloadLazyInit(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?
    ): Boolean {
        val helperClass = HostPerfOptimizationAdapter.resolveClass(
            loader,
            HostPerfOptimizationAdapter.Family.AD_APK_DOWNLOAD_HELPER,
            points
        ) ?: return false
        val updateMaxTask = KavaMemberLookup.declaredMethods(helperClass, makeAccessible = true) {
            !it.isStatic &&
                it.name == "updateMaxTask" &&
                it.parameterCount == 1 &&
                Context::class.java.isAssignableFrom(it.parameterTypes[0]) &&
                it.returnType == Void.TYPE
        }.singleOrNull() ?: return false

        // 9.10–9.25 为唯一 static (Context)->Void 自动恢复入口；8.84–8.94 为非 updateMaxTask 的唯一实例 (Context)->Void 入口。
        val autoResume = KavaMemberLookup.declaredMethods(helperClass, makeAccessible = true) {
            it.isStatic &&
                !it.isBridge &&
                !it.isSynthetic &&
                it.parameterCount == 1 &&
                Context::class.java.isAssignableFrom(it.parameterTypes[0]) &&
                it.returnType == Void.TYPE
        }.singleOrNull() ?: KavaMemberLookup.declaredMethods(helperClass, makeAccessible = true) {
            !it.isStatic &&
                !it.isBridge &&
                !it.isSynthetic &&
                it.name != "updateMaxTask" &&
                it.parameterCount == 1 &&
                Context::class.java.isAssignableFrom(it.parameterTypes[0]) &&
                it.returnType == Void.TYPE
        }.singleOrNull()

        // 信息流广告卡曝光会调用公开接口方法 GAdDownload.init(Context, WhiteApk, IExtraInfo)，
        // 在保留本地已安装校验与内存缓存的前提下，通过作用域标记阻止其被动拉起 ADDownloadService。
        val passiveInit = KavaMemberLookup.declaredMethods(helperClass, makeAccessible = true) {
            !it.isStatic &&
                it.name == "init" &&
                it.parameterCount == 3 &&
                Context::class.java.isAssignableFrom(it.parameterTypes[0]) &&
                it.returnType == Void.TYPE
        }.singleOrNull()

        val logged = AtomicBoolean(false)
        var hookedAny = false
        for (method in listOfNotNull(updateMaxTask, autoResume)) {
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.ad_apk_download_${method.name}",
                    method.declaringClass,
                    method.name,
                    *method.parameterTypes
                ) {
                    before {
                        result = null
                        if (logged.compareAndSet(false, true)) {
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                            environment.logInfo("host_lazy_ad_apk_download", "[BIL] 已延迟冷启动广告 APK 下载服务预绑定")
                        }
                    }
                }
            }.onFailure { throwable ->
                environment.logError("host_lazy_ad_apk_${method.name}_err", "[BIL] 广告 APK 下载懒启动注册失败: $throwable")
            }.isSuccess
            if (ok) hookedAny = true
        }
        if (passiveInit != null) {
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.ad_apk_download_passive_init",
                    passiveInit.declaringClass,
                    passiveInit.name,
                    *passiveInit.parameterTypes
                ) {
                    before {
                        passiveAdDownloadInitDepth.set((passiveAdDownloadInitDepth.get() ?: 0) + 1)
                    }
                    after {
                        val next = (passiveAdDownloadInitDepth.get() ?: 1) - 1
                        passiveAdDownloadInitDepth.set(if (next > 0) next else 0)
                    }
                }
            }.onFailure { throwable ->
                environment.logError("host_lazy_ad_apk_init_err", "[BIL] 广告 APK 被动 init 懒启动注册失败: $throwable")
            }.isSuccess
            if (ok) hookedAny = true
        }
        return hookedAny
    }

    private fun installStorageProviderInProcess(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        val providerClass = KavaMemberLookup.classOrNull(loader, STORAGE_PROVIDER_CLASS) ?: return false
        val queryMethod = KavaMemberLookup.methodOrNull(
            ContentResolver::class.java,
            "query",
            Uri::class.java,
            Array<String>::class.java,
            Bundle::class.java,
            CancellationSignal::class.java
        )?.takeIf { !it.isStatic && it.makeAccessible() } ?: return false
        val resolverContextField = KavaMemberLookup.fieldOrNull(ContentResolver::class.java, "mContext")
            ?.takeIf { !it.isStatic && it.makeAccessible() }

        val queryLogged = AtomicBoolean(false)
        val ok = runCatching {
            environment.registrar.exact(
                "$ID.storage_provider_query",
                queryMethod.declaringClass,
                queryMethod.name,
                Uri::class.java,
                Array<String>::class.java,
                Bundle::class.java,
                CancellationSignal::class.java
            ) {
                before {
                    val uri = argOrNull(0) as? Uri ?: return@before
                    if (!HostLazyProcessPolicy.shouldServeStorageProviderLocally(uri.authority)) return@before
                    val context = resolveResolverContext(instance, resolverContextField) ?: return@before
                    val provider = getOrCreateLocalStorageProvider(environment, context, providerClass) ?: return@before
                    @Suppress("UNCHECKED_CAST")
                    val projection = argOrNull(1) as? Array<String>
                    val cursor = runCatching {
                        provider.query(uri, projection, null, null, null)
                    }.getOrElse { throwable ->
                        environment.logError(
                            "host_lazy_storage_provider_query_err",
                            "[BIL] 本地 StorageProvider.query 失败，回退宿主跨进程: $throwable"
                        )
                        return@before
                    }
                    result = cursor
                    if (queryLogged.compareAndSet(false, true)) {
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                        environment.logInfo(
                            "host_lazy_storage_provider_local",
                            "[BIL] 已将 StorageProvider(${uri.lastPathSegment}) 转为同进程查询，避免拉起 :download"
                        )
                    }
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_lazy_storage_provider_err", "[BIL] StorageProvider 本地化注册失败: $throwable")
        }.isSuccess
        if (!ok) return false

        // 同步拦截 update，确保外置 SAF URI 变更写回同一进程的 SharedPreferences("storage") 且不误起 :download。
        val updateMethod = if (AndroidVersion.isAtLeast(AndroidVersion.R)) {
            KavaMemberLookup.methodOrNull(
                ContentResolver::class.java,
                "update",
                Uri::class.java,
                ContentValues::class.java,
                Bundle::class.java
            )?.takeIf { !it.isStatic && it.makeAccessible() }
        } else {
            KavaMemberLookup.methodOrNull(
                ContentResolver::class.java,
                "update",
                Uri::class.java,
                ContentValues::class.java,
                String::class.java,
                Array<String>::class.java
            )?.takeIf { !it.isStatic && it.makeAccessible() }
        }
        if (updateMethod != null) {
            runCatching {
                environment.registrar.exact(
                    "$ID.storage_provider_update",
                    updateMethod.declaringClass,
                    updateMethod.name,
                    *updateMethod.parameterTypes
                ) {
                    before {
                        val uri = argOrNull(0) as? Uri ?: return@before
                        if (!HostLazyProcessPolicy.shouldServeStorageProviderLocally(uri.authority)) return@before
                        val values = argOrNull(1) as? ContentValues ?: return@before
                        val context = resolveResolverContext(instance, resolverContextField) ?: return@before
                        val provider = getOrCreateLocalStorageProvider(environment, context, providerClass) ?: return@before
                        val updated = runCatching {
                            provider.update(uri, values, null, null)
                        }.getOrElse { throwable ->
                            environment.logError(
                                "host_lazy_storage_provider_update_err",
                                "[BIL] 本地 StorageProvider.update 失败，回退宿主跨进程: $throwable"
                            )
                            return@before
                        }
                        result = updated
                    }
                }
            }.onFailure { throwable ->
                environment.logError("host_lazy_storage_provider_update_reg_err", "[BIL] StorageProvider.update 注册失败: $throwable")
            }
        }
        return true
    }

    private fun installUnusedWidgetBroadcastCut(environment: HookEnvironment): Boolean {
        val contextImplClass = KavaMemberLookup.classOrNull(
            Context::class.java.classLoader,
            CONTEXT_IMPL_CLASS
        ) ?: return false
        val send1 = KavaMemberLookup.methodOrNull(
            contextImplClass,
            "sendBroadcast",
            Intent::class.java
        )?.takeIf { !it.isStatic && it.makeAccessible() }
        val send2 = KavaMemberLookup.methodOrNull(
            contextImplClass,
            "sendBroadcast",
            Intent::class.java,
            String::class.java
        )?.takeIf { !it.isStatic && it.makeAccessible() }
        if (send1 == null && send2 == null) return false

        val logged = AtomicBoolean(false)
        var hookedAny = false
        for (method in listOfNotNull(send1, send2)) {
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.widget_broadcast_${method.parameterCount}",
                    method.declaringClass,
                    method.name,
                    *method.parameterTypes
                ) {
                    before {
                        val intent = argOrNull(0) as? Intent ?: return@before
                        val targets = HostLazyProcessPolicy.resolveTargetWidgetProviders(
                            intent.component?.className,
                            intent.action
                        )
                        if (targets.isEmpty()) return@before
                        val context = instance as? Context ?: return@before
                        if (!hasAnyActiveAppWidget(context, targets)) {
                            result = null
                            if (logged.compareAndSet(false, true)) {
                                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                                environment.logInfo(
                                    "host_lazy_widget_broadcast_cut",
                                    "[BIL] 已跳过无桌面实例的 :widgetProvider 广播: component=${intent.component?.className} action=${intent.action}"
                                )
                            }
                        }
                    }
                }
            }.onFailure { throwable ->
                environment.logError(
                    "host_lazy_widget_broadcast_err",
                    "[BIL] :widgetProvider 空广播拦截注册失败: $throwable"
                )
            }.isSuccess
            if (ok) hookedAny = true
        }
        return hookedAny
    }

    private fun hasAnyActiveAppWidget(context: Context, providerClassNames: List<String>): Boolean {
        val manager = runCatching { AppWidgetManager.getInstance(context) }.getOrNull() ?: return true
        for (className in providerClassNames) {
            val ids = runCatching {
                manager.getAppWidgetIds(ComponentName(TARGET_PACKAGE, className))
            }.getOrNull() ?: return true
            if (ids.isNotEmpty()) return true
        }
        return false
    }

    private fun resolveResolverContext(resolver: Any?, mContextField: Field?): Context? {
        ReflectAccess.currentApplication()?.let { return it }
        if (resolver != null && mContextField != null) {
            runCatching { mContextField.get(resolver) as? Context }.getOrNull()?.let { return it }
        }
        return null
    }

    private fun getOrCreateLocalStorageProvider(
        environment: HookEnvironment,
        context: Context,
        providerClass: Class<*>
    ): ContentProvider? {
        localStorageProvider?.let { return it }
        if (localStorageProviderFailed) return null
        return synchronized(storageProviderLock) {
            localStorageProvider?.let { return@synchronized it }
            if (localStorageProviderFailed) return@synchronized null
            runCatching {
                val appContext = context.applicationContext ?: context
                val ctor = KavaMemberLookup.declaredConstructors(providerClass, makeAccessible = true) {
                    it.parameterCount == 0
                }.singleOrNull() ?: return@runCatching null
                val provider = ctor.newInstance() as? ContentProvider ?: return@runCatching null
                val info = ProviderInfo().apply {
                    authority = HostLazyProcessPolicy.STORAGE_PROVIDER_AUTHORITY
                    packageName = appContext.packageName
                    name = STORAGE_PROVIDER_CLASS
                    applicationInfo = appContext.applicationInfo
                    exported = false
                }
                provider.attachInfo(appContext, info)
                provider
            }.onSuccess { provider ->
                if (provider != null) {
                    localStorageProvider = provider
                } else {
                    localStorageProviderFailed = true
                }
            }.onFailure { throwable ->
                localStorageProviderFailed = true
                environment.logError(
                    "host_lazy_storage_provider_init_err",
                    "[BIL] 本地 StorageProvider 初始化失败，回退宿主跨进程: $throwable"
                )
            }.getOrNull()
        }
    }

    private fun resolveHostKotlinUnit(loader: ClassLoader): Any? {
        val unitClass = KavaMemberLookup.classOrNull(loader, KOTLIN_UNIT_CLASS) ?: return null
        val instanceField: Field = KavaMemberLookup.fieldOrNull(unitClass, "INSTANCE")
            ?.takeIf { it.isStatic && it.makeAccessible() } ?: return null
        return runCatching { instanceField.get(null) }.getOrNull()
    }

    companion object {
        const val ID = "host_lazy_process_opt"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "host_lazy_process_opt_status"
        private const val GROUP_PREHEAT = "preheat"
        private const val GROUP_PREWARM_WEB = "prewarm_web"
        private const val GROUP_WEBVIEW_UA = "webview_ua"
        private const val GROUP_KDOWNLOADER = "kdownloader"
        private const val GROUP_VIDEO_DOWNLOAD = "video_download"
        private const val GROUP_GAME_DOWNLOAD = "game_download"
        private const val GROUP_AD_APK_DOWNLOAD = "ad_apk_download"
        private const val GROUP_STORAGE_PROVIDER = "storage_provider"
        private const val GROUP_WIDGET_BROADCAST = "widget_broadcast"
        private val LAZY_GROUPS = arrayOf(
            GROUP_PREHEAT,
            GROUP_PREWARM_WEB,
            GROUP_WEBVIEW_UA,
            GROUP_KDOWNLOADER,
            GROUP_VIDEO_DOWNLOAD,
            GROUP_GAME_DOWNLOAD,
            GROUP_AD_APK_DOWNLOAD,
            GROUP_STORAGE_PROVIDER,
            GROUP_WIDGET_BROADCAST
        )
        private const val CONTEXT_IMPL_CLASS = "android.app.ContextImpl"
        private const val KOTLIN_UNIT_CLASS = "kotlin.Unit"
        private const val PREHEAT_MINI_RUNTIME_CLASS =
            "com.bilibili.gripper.container.flash.miniruntime.PreheatMiniRuntimeXKt"
        private const val VIDEO_DOWNLOAD_INIT_LAMBDA_CLASS =
            "video.biz.offline.base.facade.client.VideoDownloadClientV2\$init\$1"
        private val VIDEO_DOWNLOAD_FACADE_UTILS_CANDIDATES = arrayOf(
            "video.biz.offline.base.facade.utils.a",
            "video.biz.offline.base.facade.utils.FacadeExtKt"
        )
        private const val PRE_GAME_DOWNLOAD_MANAGER_CLASS =
            "com.bilibili.biligame.predownloader.PreGameDownloadManagerTri"
        private const val GAME_DOWNLOAD_MANAGER_TRI_CLASS =
            "com.bilibili.biligame.downloader.GameDownloadManagerTri"
        private const val STORAGE_PROVIDER_CLASS = "tv.danmaku.bili.provider.StorageProvider"
        private val WEBVIEW_PACKAGE_CANDIDATES = arrayOf(
            "com.google.android.webview",
            "com.android.webview",
            "com.android.chrome"
        )

        private val PRE_GAME_COLD_START_METHODS = setOf(
            "init",
            "actionCache",
            "clearPreRes"
        )

        private val GAME_TRI_COLD_START_MAINTENANCE_METHODS = setOf(
            "autoResumeDownloadTask",
            "checkAutoResumeDownloadTask",
            "checkColdStartInstallStatus",
            "checkDownloadInstallStatus",
            "checkDownloadedGameStatus",
            "checkSpaceAndResumeDownloadTask",
            "reportCache"
        )

        // 仅在 DownloadService 尚未绑定时跳过状态探针/空暂停/启动缓存读取；
        // 一旦用户真实发起游戏下载并绑定服务，所有回调与暂停/缓存查询照常工作。
        private val GAME_TRI_IF_UNBOUND_SKIP_METHODS = setOf(
            "handleCache",
            "handlePauseAll",
            "registerDownloadStatus",
            "registerDownloadStatusBatch"
        )

        private val GAME_COLD_START_MAINTENANCE_METHODS = setOf(
            "actionAutoResumeDownload",
            "actionCheckAutoResumeDownload",
            "actionCacheCheckInstall",
            "actionCacheReport",
            "actionCheckSpaceAndResumeDownload"
        )

        private val GAME_CLIENT_IF_UNBOUND_SKIP_METHODS = setOf(
            "actionCache",
            "actionPauseAll",
            "actionInit",
            "batchActionInit"
        )
    }
}

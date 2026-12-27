// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedNonSystemOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedOwners
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.hasAllClasses
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConcreteClass
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConcreteMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConclusive
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import org.json.JSONObject
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 宿主性能优化链路跨版本结构定位缓存（抗单字母混淆漂移与 R8 9.21+ 根包扁平化）。
 *
 * 仅持久化经运行时 ABI 复验后的类名；热路径每次恢复仍必须重新校验宿主接口、方法签名与字段结构，
 * 绝不盲信缓存类名。
 */
data class HostPerfOptimizationPoints(
    val kdownloaderProvider: String? = null,
    val gameDownloadClient: String? = null,
    val adApkDownloadHelper: String? = null,
    val feeMmaProcessor: String? = null,
    val feeMmaFacade: String? = null,
    val feeMmaBaseReporter: String? = null,
    val adUiEventDispatcher: String? = null,
    val adUiEventQueue: String? = null
) {
    fun isEmpty(): Boolean =
        kdownloaderProvider == null &&
            gameDownloadClient == null &&
            adApkDownloadHelper == null &&
            feeMmaProcessor == null &&
            feeMmaFacade == null &&
            feeMmaBaseReporter == null &&
            adUiEventDispatcher == null &&
            adUiEventQueue == null

    internal fun classNameFor(family: HostPerfOptimizationAdapter.Family): String? = when (family) {
        HostPerfOptimizationAdapter.Family.KDOWNLOADER_PROVIDER -> kdownloaderProvider
        HostPerfOptimizationAdapter.Family.GAME_DOWNLOAD_CLIENT -> gameDownloadClient
        HostPerfOptimizationAdapter.Family.AD_APK_DOWNLOAD_HELPER -> adApkDownloadHelper
        HostPerfOptimizationAdapter.Family.FEE_MMA_PROCESSOR -> feeMmaProcessor
        HostPerfOptimizationAdapter.Family.FEE_MMA_FACADE -> feeMmaFacade
        HostPerfOptimizationAdapter.Family.FEE_MMA_BASE_REPORTER -> feeMmaBaseReporter
        HostPerfOptimizationAdapter.Family.AD_UI_EVENT_DISPATCHER -> adUiEventDispatcher
        HostPerfOptimizationAdapter.Family.AD_UI_EVENT_QUEUE -> adUiEventQueue
    }

    fun isStructurallyValid(): Boolean = HostPerfOptimizationAdapter.Family.entries.all { family ->
        val name = classNameFor(family) ?: return@all true
        HostPerfOptimizationAdapter.allowedOwnerName(family, name)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        for (family in HostPerfOptimizationAdapter.Family.entries) {
            val owner = classNameFor(family)
            if (owner != null) put(family.jsonKey, owner)
        }
    }

    companion object {
        private fun readOwner(value: JSONObject, family: HostPerfOptimizationAdapter.Family): String? {
            if (!value.has(family.jsonKey)) return null
            if (value.isNull(family.jsonKey)) error("null value for ${family.jsonKey}")
            val raw = value.opt(family.jsonKey) as? String ?: error("non-string value for ${family.jsonKey}")
            require(HostPerfOptimizationAdapter.allowedOwnerName(family, raw)) { "invalid owner for ${family.jsonKey}" }
            return raw
        }

        internal fun fromMap(values: Map<HostPerfOptimizationAdapter.Family, String>): HostPerfOptimizationPoints? {
            if (values.isEmpty()) return null
            return HostPerfOptimizationPoints(
                kdownloaderProvider = values[HostPerfOptimizationAdapter.Family.KDOWNLOADER_PROVIDER],
                gameDownloadClient = values[HostPerfOptimizationAdapter.Family.GAME_DOWNLOAD_CLIENT],
                adApkDownloadHelper = values[HostPerfOptimizationAdapter.Family.AD_APK_DOWNLOAD_HELPER],
                feeMmaProcessor = values[HostPerfOptimizationAdapter.Family.FEE_MMA_PROCESSOR],
                feeMmaFacade = values[HostPerfOptimizationAdapter.Family.FEE_MMA_FACADE],
                feeMmaBaseReporter = values[HostPerfOptimizationAdapter.Family.FEE_MMA_BASE_REPORTER],
                adUiEventDispatcher = values[HostPerfOptimizationAdapter.Family.AD_UI_EVENT_DISPATCHER],
                adUiEventQueue = values[HostPerfOptimizationAdapter.Family.AD_UI_EVENT_QUEUE]
            ).takeIf { !it.isEmpty() && it.isStructurallyValid() }
        }

        fun fromJson(value: JSONObject): HostPerfOptimizationPoints? = runCatching {
            val map = HashMap<HostPerfOptimizationAdapter.Family, String>(HostPerfOptimizationAdapter.Family.entries.size)
            for (family in HostPerfOptimizationAdapter.Family.entries) {
                val owner = readOwner(value, family)
                if (owner != null) map[family] = owner
            }
            fromMap(map)
        }.getOrNull()
    }
}

/**
 * 宿主子进程懒启动与运行时优化的 8 个混淆边界结构适配器。
 *
 * 所有 8 条查询与运行时复验规则均经 HostLab 16 版本（8.84.0–9.25.0）交叉核实，覆盖包内单字母混淆与
 * 9.21+/9.25+ R8 根包扁平化形态。
 */
internal object HostPerfOptimizationAdapter {
    const val ANDROID_CONTEXT = "android.content.Context"
    const val KDOWNLOADER_INTERFACE = "kntr.base.downloader.IDownloader"
    const val KDOWNLOADER_FEATURE = "kntr.base.downloader.KDownloaderFeature"
    const val GAME_DOWNLOAD_SERVICE_INTERFACE = "com.bilibili.game.IDownloadService"
    const val GAD_DOWNLOAD_INTERFACE = "com.bilibili.gripper.api.ad.core.GAdDownload"
    const val FEE_MMA_BASE_RECORD = "com.bilibili.ad.core.report.fee_mma.BaseRecord"
    const val AD_REPORT_INFO = "com.bilibili.adcommon.data.IAdReportInfo"
    const val AD_EXTRA_PARAMS = "com.bilibili.gripper.api.ad.core.report.ExtraParams"
    const val AD_MOTION = "com.bilibili.adcommon.basic.Motion"
    const val AD_ALARM_EVENT = "com.bilibili.gripper.api.ad.core.alarm.AdAlarmEvent"
    const val AD_REPORT_PRESET = "com.bilibili.gripper.api.ad.core.report.IReportPreset"
    const val AD_EXECUTOR = "com.bilibili.ad.comm.utils.Executor"
    const val FASTJSON_OBJECT = "com.alibaba.fastjson.JSONObject"
    const val KOTLIN_FUNCTION1 = "kotlin.jvm.functions.Function1"

    private const val KDOWNLOADER_PACKAGE = "kntr.base.downloader."
    private const val GAME_PACKAGE = "com.bilibili.game."
    private const val AD_APK_DOWNLOAD_PACKAGE = "com.bilibili.ad.core.apkdownload."
    private const val FEE_MMA_PACKAGE = "com.bilibili.ad.core.report.fee_mma."

    enum class Family(val query: DexAssistQuery, val diagnostic: String, val jsonKey: String) {
        KDOWNLOADER_PROVIDER(
            DexAssistQuery.HOST_PERF_KDOWNLOADER_PROVIDER,
            "dex.assist.host_perf.kdownloader_provider",
            "kdownloader_provider"
        ),
        GAME_DOWNLOAD_CLIENT(
            DexAssistQuery.HOST_PERF_GAME_DOWNLOAD_CLIENT,
            "dex.assist.host_perf.game_download_client",
            "game_download_client"
        ),
        AD_APK_DOWNLOAD_HELPER(
            DexAssistQuery.HOST_PERF_AD_APK_DOWNLOAD_HELPER,
            "dex.assist.host_perf.ad_apk_download_helper",
            "ad_apk_download_helper"
        ),
        FEE_MMA_PROCESSOR(
            DexAssistQuery.HOST_PERF_FEE_MMA_PROCESSOR,
            "dex.assist.host_perf.fee_mma_processor",
            "fee_mma_processor"
        ),
        FEE_MMA_FACADE(
            DexAssistQuery.HOST_PERF_FEE_MMA_FACADE,
            "dex.assist.host_perf.fee_mma_facade",
            "fee_mma_facade"
        ),
        FEE_MMA_BASE_REPORTER(
            DexAssistQuery.HOST_PERF_FEE_MMA_BASE_REPORTER,
            "dex.assist.host_perf.fee_mma_base_reporter",
            "fee_mma_base_reporter"
        ),
        AD_UI_EVENT_DISPATCHER(
            DexAssistQuery.HOST_PERF_AD_UI_EVENT_DISPATCHER,
            "dex.assist.host_perf.ad_ui_event_dispatcher",
            "ad_ui_event_dispatcher"
        ),
        AD_UI_EVENT_QUEUE(
            DexAssistQuery.HOST_PERF_AD_UI_EVENT_QUEUE,
            "dex.assist.host_perf.ad_ui_event_queue",
            "ad_ui_event_queue"
        )
    }

    val lazyProcessFamilies: Set<Family> = setOf(
        Family.KDOWNLOADER_PROVIDER,
        Family.GAME_DOWNLOAD_CLIENT,
        Family.AD_APK_DOWNLOAD_HELPER
    )

    val runtimeOptFamilies: Set<Family> = setOf(
        Family.FEE_MMA_PROCESSOR,
        Family.FEE_MMA_FACADE,
        Family.FEE_MMA_BASE_REPORTER,
        Family.AD_UI_EVENT_DISPATCHER,
        Family.AD_UI_EVENT_QUEUE
    )

    fun allowedOwnerName(family: Family, name: String): Boolean = when (family) {
        Family.KDOWNLOADER_PROVIDER -> allowedOwner(name, KDOWNLOADER_PACKAGE)
        Family.GAME_DOWNLOAD_CLIENT -> allowedOwner(name, GAME_PACKAGE)
        Family.AD_APK_DOWNLOAD_HELPER -> allowedOwner(name, AD_APK_DOWNLOAD_PACKAGE)
        Family.FEE_MMA_PROCESSOR,
        Family.FEE_MMA_FACADE,
        Family.FEE_MMA_BASE_REPORTER -> allowedOwner(name, FEE_MMA_PACKAGE)
        Family.AD_UI_EVENT_DISPATCHER,
        Family.AD_UI_EVENT_QUEUE -> allowedNonSystemOwner(name, rejectAnonymous = true)
    }

    fun applicable(loader: ClassLoader, family: Family): Boolean = when (family) {
        Family.KDOWNLOADER_PROVIDER -> Lookup.hasClass(loader, KDOWNLOADER_INTERFACE)
        Family.GAME_DOWNLOAD_CLIENT -> Lookup.hasClass(loader, GAME_DOWNLOAD_SERVICE_INTERFACE)
        Family.AD_APK_DOWNLOAD_HELPER -> Lookup.hasClass(loader, GAD_DOWNLOAD_INTERFACE)
        Family.FEE_MMA_PROCESSOR -> Lookup.hasClass(loader, FEE_MMA_BASE_RECORD)
        Family.FEE_MMA_FACADE -> hasAllClasses(loader, AD_REPORT_INFO, AD_EXTRA_PARAMS, AD_MOTION)
        Family.FEE_MMA_BASE_REPORTER -> hasAllClasses(loader, FEE_MMA_BASE_RECORD, AD_ALARM_EVENT)
        Family.AD_UI_EVENT_DISPATCHER -> hasAllClasses(loader, AD_REPORT_PRESET, AD_EXECUTOR, KOTLIN_FUNCTION1)
        Family.AD_UI_EVENT_QUEUE -> Lookup.hasClass(loader, FASTJSON_OBJECT)
    }

    fun findProvideIDownloaderMethod(owner: Class<*>, iDownloaderClass: Class<*>): Method? =
        Lookup.declaredMethods(owner, makeAccessible = true) {
            it.isConcreteMethod(static = true) &&
                it.name == "provideIDownloader" &&
                it.returnType == iDownloaderClass &&
                it.parameterCount in 1..2 &&
                it.parameterTypes.all { param -> param == iDownloaderClass }
        }.singleOrNull()

    fun findFeeMmaDispatchMethods(owner: Class<*>, baseRecordClass: Class<*>): List<Method> =
        Lookup.declaredMethods(owner, makeAccessible = true) {
            it.isConcreteMethod(static = false) &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 2 &&
                it.parameterTypes[0] == baseRecordClass &&
                !it.parameterTypes[1].isPrimitive &&
                allowedNonSystemOwner(it.parameterTypes[1].name)
        }

    fun findAdUiDispatcherMethods(owner: Class<*>, reportPresetClass: Class<*>): List<Method> =
        Lookup.declaredMethods(owner, makeAccessible = true) {
            it.isConcreteMethod(static = true) &&
                it.returnType == Void.TYPE &&
                it.parameterCount in 3..4 &&
                it.parameterTypes[0] == String::class.java &&
                it.parameterTypes[1] == reportPresetClass &&
                !(it.parameterCount >= 4 &&
                    it.parameterTypes[it.parameterCount - 2] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[it.parameterCount - 1] == Any::class.java)
        }

    fun verify(loader: ClassLoader, family: Family, owner: Class<*>): Boolean = runCatching {
        if (!allowedOwnerName(family, owner.name)) return false
        when (family) {
            Family.KDOWNLOADER_PROVIDER -> verifyKDownloaderProvider(loader, owner)
            Family.GAME_DOWNLOAD_CLIENT -> verifyGameDownloadClient(loader, owner)
            Family.AD_APK_DOWNLOAD_HELPER -> verifyAdApkDownloadHelper(loader, owner)
            Family.FEE_MMA_PROCESSOR -> verifyFeeMmaProcessor(loader, owner)
            Family.FEE_MMA_FACADE -> verifyFeeMmaFacade(loader, owner)
            Family.FEE_MMA_BASE_REPORTER -> verifyFeeMmaBaseReporter(loader, owner)
            Family.AD_UI_EVENT_DISPATCHER -> verifyAdUiEventDispatcher(loader, owner)
            Family.AD_UI_EVENT_QUEUE -> verifyAdUiEventQueue(loader, owner)
        }
    }.getOrDefault(false)

    private fun verifyKDownloaderProvider(loader: ClassLoader, owner: Class<*>): Boolean {
        if (!owner.isConcreteClass()) return false
        val iDownloader = Lookup.classOrNull(loader, KDOWNLOADER_INTERFACE) ?: return false
        return findProvideIDownloaderMethod(owner, iDownloader) != null
    }

    private fun verifyGameDownloadClient(loader: ClassLoader, owner: Class<*>): Boolean {
        if (!owner.isConcreteClass()) return false
        val serviceInterface = Lookup.classOrNull(loader, GAME_DOWNLOAD_SERVICE_INTERFACE) ?: return false
        if (!serviceInterface.isAssignableFrom(owner)) return false
        val hasAutoResume = Lookup.declaredMethods(owner) {
            it.isConcreteMethod(static = false) &&
                it.name == "actionAutoResumeDownload" &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 1 &&
                it.parameterTypes[0].name == ANDROID_CONTEXT
        }.singleOrNull() != null
        val hasIsBound = Lookup.declaredMethods(owner) {
            it.isConcreteMethod(static = false) &&
                it.name == "isServiceBound" &&
                it.parameterCount == 0 &&
                it.returnType == Boolean::class.javaPrimitiveType
        }.singleOrNull() != null
        return hasAutoResume && hasIsBound
    }

    private fun verifyAdApkDownloadHelper(loader: ClassLoader, owner: Class<*>): Boolean {
        if (!owner.isConcreteClass()) return false
        val gAdDownload = Lookup.classOrNull(loader, GAD_DOWNLOAD_INTERFACE) ?: return false
        if (!gAdDownload.isAssignableFrom(owner)) return false
        val hasUpdateMaxTask = Lookup.declaredMethods(owner) {
            it.isConcreteMethod(static = false) &&
                it.name == "updateMaxTask" &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 1 &&
                it.parameterTypes[0].name == ANDROID_CONTEXT
        }.singleOrNull() != null
        val hasInit = Lookup.declaredMethods(owner) {
            it.isConcreteMethod(static = false) &&
                it.name == "init" &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 3 &&
                it.parameterTypes[0].name == ANDROID_CONTEXT
        }.singleOrNull() != null
        return hasUpdateMaxTask && hasInit
    }

    private fun verifyFeeMmaProcessor(loader: ClassLoader, owner: Class<*>): Boolean {
        if (!owner.isConcreteClass()) return false
        val baseRecord = Lookup.classOrNull(loader, FEE_MMA_BASE_RECORD) ?: return false
        val alarmEvent = Lookup.classOrNull(loader, AD_ALARM_EVENT)
        val looksLikeBaseReporter = alarmEvent != null && Lookup.declaredMethods(owner) {
            it.isConcreteMethod() &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 4 &&
                it.parameterTypes[0] == alarmEvent &&
                it.parameterTypes[1] == Int::class.javaPrimitiveType &&
                it.parameterTypes[2] == String::class.java &&
                it.parameterTypes[3] == baseRecord
        }.isNotEmpty()
        return !looksLikeBaseReporter && findFeeMmaDispatchMethods(owner, baseRecord).isNotEmpty()
    }

    private fun verifyFeeMmaFacade(loader: ClassLoader, owner: Class<*>): Boolean {
        if (!owner.isConcreteClass()) return false
        val reportInfo = Lookup.classOrNull(loader, AD_REPORT_INFO) ?: return false
        val extraParams = Lookup.classOrNull(loader, AD_EXTRA_PARAMS) ?: return false
        val motion = Lookup.classOrNull(loader, AD_MOTION) ?: return false
        val hasBoolGate = Lookup.declaredMethods(owner) {
            it.isConcreteMethod() &&
                it.returnType == Boolean::class.javaPrimitiveType &&
                it.parameterCount == 2 &&
                it.parameterTypes[0] == reportInfo &&
                it.parameterTypes[1] == extraParams
        }.singleOrNull() != null
        val hasMotionEntry = Lookup.declaredMethods(owner) {
            it.isConcreteMethod() &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 4 &&
                it.parameterTypes[0] == reportInfo &&
                it.parameterTypes[1] == motion &&
                it.parameterTypes[2] == List::class.java &&
                it.parameterTypes[3] == String::class.java
        }.singleOrNull() != null
        return hasBoolGate && hasMotionEntry
    }

    private fun verifyFeeMmaBaseReporter(loader: ClassLoader, owner: Class<*>): Boolean {
        // BaseReporter 可为抽象基类（由子类实现具体上报），仅要求非接口且具备具体回放与告警方法。
        if (owner.isInterface) return false
        val baseRecord = Lookup.classOrNull(loader, FEE_MMA_BASE_RECORD) ?: return false
        val alarmEvent = Lookup.classOrNull(loader, AD_ALARM_EVENT) ?: return false
        val hasAlarmAnchor = Lookup.declaredMethods(owner) {
            it.isConcreteMethod() &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 4 &&
                it.parameterTypes[0] == alarmEvent &&
                it.parameterTypes[1] == Int::class.javaPrimitiveType &&
                it.parameterTypes[2] == String::class.java &&
                it.parameterTypes[3] == baseRecord
        }.isNotEmpty()
        val hasReplayMethod = Lookup.declaredMethods(owner) {
            it.isConcreteMethod(static = false) &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType
        }.singleOrNull() != null
        return hasAlarmAnchor && hasReplayMethod
    }

    private fun verifyAdUiEventDispatcher(loader: ClassLoader, owner: Class<*>): Boolean {
        if (!owner.isConcreteClass()) return false
        val reportPreset = Lookup.classOrNull(loader, AD_REPORT_PRESET) ?: return false
        val function1 = Lookup.classOrNull(loader, KOTLIN_FUNCTION1) ?: return false
        return Lookup.declaredMethods(owner) {
            it.isConcreteMethod(static = true) &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 3 &&
                it.parameterTypes[0] == String::class.java &&
                it.parameterTypes[1] == reportPreset &&
                it.parameterTypes[2] == function1
        }.singleOrNull() != null
    }

    private fun verifyAdUiEventQueue(loader: ClassLoader, owner: Class<*>): Boolean {
        if (!owner.isConcreteClass()) return false
        val fastJson = Lookup.classOrNull(loader, FASTJSON_OBJECT) ?: return false
        val hasEnqueue = Lookup.declaredMethods(owner) {
            it.isConcreteMethod(static = true) &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == fastJson
        }.singleOrNull() != null
        val hasFlush = Lookup.declaredMethods(owner) {
            it.isConcreteMethod(static = true) &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == Boolean::class.javaPrimitiveType
        }.singleOrNull() != null
        if (!hasEnqueue || !hasFlush) return false
        val fields = Lookup.declaredFields(owner) { !it.isSynthetic }
        return fields.size in 4..6 &&
            fields.any { Modifier.isStatic(it.modifiers) && it.type == owner } &&
            fields.count { it.type == AtomicBoolean::class.java } == 1 &&
            fields.count { it.type == Int::class.javaPrimitiveType } in 1..2 &&
            fields.any { !it.type.isPrimitive && it.type != owner && allowedNonSystemOwner(it.type.name) }
    }

    fun resolveClass(loader: ClassLoader, family: Family, cached: HostPerfOptimizationPoints?): Class<*>? {
        val name = cached?.classNameFor(family)?.takeIf { allowedOwnerName(family, it) } ?: return null
        return Lookup.classOrNull(loader, name)?.takeIf { verify(loader, family, it) }
    }

    fun planned(
        loader: ClassLoader,
        cached: HostPerfOptimizationPoints?,
        attemptedMissing: Set<Family>,
        enabled: Boolean
    ): Set<Family> {
        if (!enabled) return emptySet()
        return Family.entries.filterTo(linkedSetOf()) { family ->
            family !in attemptedMissing &&
                applicable(loader, family) &&
                resolveClass(loader, family, cached) == null
        }
    }

    private fun locateSingleFamily(
        loader: ClassLoader,
        session: DexAssistSession?,
        cached: HostPerfOptimizationPoints?,
        planned: Set<Family>,
        family: Family
    ): String? {
        resolveClass(loader, family, cached)?.let { return it.name }
        if (family !in planned || !applicable(loader, family)) return null
        val owners = session.boundedOwners(family.query) ?: return null
        return owners.filter { verify(loader, family, it) }
            .distinctBy(Class<*>::getName)
            .singleOrNull()
            ?.name
    }

    fun locate(
        loader: ClassLoader,
        session: DexAssistSession?,
        enabled: Boolean,
        cached: HostPerfOptimizationPoints? = null,
        planned: Set<Family> = Family.entries.toSet()
    ): HostPerfOptimizationPoints? {
        if (!enabled) return cached
        val found = HashMap<Family, String>(Family.entries.size)
        for (family in Family.entries) {
            val owner = locateSingleFamily(loader, session, cached, planned, family)
            if (owner != null) found[family] = owner
        }
        return HostPerfOptimizationPoints.fromMap(found)
    }

    fun merge(
        live: HostPerfOptimizationPoints?,
        cached: HostPerfOptimizationPoints?
    ): HostPerfOptimizationPoints? {
        if (live == null) return cached
        if (cached == null) return live
        val merged = HashMap<Family, String>(Family.entries.size)
        for (family in Family.entries) {
            val owner = live.classNameFor(family) ?: cached.classNameFor(family)
            if (owner != null) merged[family] = owner
        }
        return HostPerfOptimizationPoints.fromMap(merged)
    }

    fun conclusive(result: DexAssistResult?): Boolean = isConclusive(result)
}

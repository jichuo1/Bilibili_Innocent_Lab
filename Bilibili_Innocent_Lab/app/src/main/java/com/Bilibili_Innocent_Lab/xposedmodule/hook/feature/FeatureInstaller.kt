// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.StartupTrace
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.HookExceptionPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator
import java.lang.reflect.Constructor

internal interface HookRegistrar {
    val rootRegistrar: HookRegistrar get() = this

    fun first(
        id: String,
        className: String,
        methodName: String,
        block: ModernMemberHookCreator.() -> Unit
    )

    fun all(
        id: String,
        className: String,
        methodName: String,
        block: ModernMemberHookCreator.() -> Unit
    )

    fun exact(
        id: String,
        owner: Class<*>,
        methodName: String,
        vararg parameterTypes: Class<*>,
        block: ModernMemberHookCreator.() -> Unit
    )

    /**
     * [exceptionPolicy] 保持默认即可；只有“必须让宿主方法以指定异常结束”的 Hook 才改成
     * [HookExceptionPolicy.DELIVER_TO_HOST]，且回调体要自行保证不逃逸其他异常。
     */
    fun adapted(
        id: String,
        point: VersionAdapter.HookPoint,
        exceptionPolicy: HookExceptionPolicy = HookExceptionPolicy.PROTECT_HOST,
        block: ModernMemberHookCreator.() -> Unit
    )

    fun constructor(
        id: String,
        constructor: Constructor<*>,
        block: ModernMemberHookCreator.() -> Unit
    )
}

/**
 * 把经它登记的每个 Hook 的“故障归属”设为所属功能；其余行为原样委托。
 * 回调里逃出的异常因此能计入该功能的运行时错误证据（见 `HookFaultBridge`）。
 */
internal class FeatureScopedRegistrar(
    private val base: HookRegistrar,
    private val featureId: String
) : HookRegistrar {
    override val rootRegistrar: HookRegistrar get() = base.rootRegistrar

    private fun owned(block: ModernMemberHookCreator.() -> Unit): ModernMemberHookCreator.() -> Unit = {
        faultOwner = featureId
        block()
    }

    override fun first(id: String, className: String, methodName: String, block: ModernMemberHookCreator.() -> Unit) =
        base.first(id, className, methodName, owned(block))

    override fun all(id: String, className: String, methodName: String, block: ModernMemberHookCreator.() -> Unit) =
        base.all(id, className, methodName, owned(block))

    override fun exact(
        id: String,
        owner: Class<*>,
        methodName: String,
        vararg parameterTypes: Class<*>,
        block: ModernMemberHookCreator.() -> Unit
    ) = base.exact(id, owner, methodName, *parameterTypes, block = owned(block))

    override fun adapted(
        id: String,
        point: VersionAdapter.HookPoint,
        exceptionPolicy: HookExceptionPolicy,
        block: ModernMemberHookCreator.() -> Unit
    ) = base.adapted(id, point, exceptionPolicy, owned(block))

    override fun constructor(id: String, constructor: Constructor<*>, block: ModernMemberHookCreator.() -> Unit) =
        base.constructor(id, constructor, owned(block))
}

/** 每个功能安装器的最小边界；安装失败不影响后续功能。 */
internal interface FeatureInstaller {
    val id: String
    /** Enabled leaf capabilities expected to produce independent installation evidence. */
    val capabilityIds: List<String> get() = emptyList()

    fun install(environment: HookEnvironment): FeatureInstallResult
}

/**
 * 支持后台版本适配完成后增量重试/补装的安装器契约。
 *
 * 安装器自身负责保持幂等与局部状态隔离；协调器只负责统一调度：
 * 1. 在回调线程通过 [prepareAdaptedRetry] 更新适配结果并筛选需要重试的项；
 * 2. 在主线程再次复核 [isAdaptationRetryPending]，通过 [retryAdapted] 按序执行，
 *    并对单个安装器的异常做隔离，避免阻断后续重适配项。
 */
internal interface AdaptRetryableInstaller : FeatureInstaller {
    val isAdaptationRetryPending: Boolean

    fun prepareAdaptedRetry(adapted: VersionAdapter.AdaptResult?): Boolean

    fun retryAdapted(
        environment: HookEnvironment,
        coordinator: FeatureInstallCoordinator
    ) {
        if (isAdaptationRetryPending) {
            coordinator.installAll(listOf(this))
        }
    }

    fun onAdaptationFailed() = Unit
}

/** 轻量可重适配点位槽，替代入口文件中散落的手动 AtomicReference 样板。 */
internal class AdaptValueSlot<T>(initial: T) {
    @Volatile
    var value: T = initial

    fun read(): T = value
}

/** 为既有安装器提供无侵入的 [AdaptRetryableInstaller] 包装，保留原签名与幂等边界。 */
internal fun <T : FeatureInstaller> T.asAdaptRetryable(
    requiresRetry: T.() -> Boolean,
    onUpdate: T.(VersionAdapter.AdaptResult?) -> Unit = {},
    onRetry: T.(HookEnvironment, FeatureInstallCoordinator) -> Unit = { _, coordinator ->
        if (requiresRetry()) coordinator.installAll(listOf(this))
    },
    onFail: T.() -> Unit = {}
): AdaptRetryableInstaller = object : AdaptRetryableInstaller, FeatureInstaller by this {
    override val isAdaptationRetryPending: Boolean
        get() = requiresRetry()

    override fun prepareAdaptedRetry(adapted: VersionAdapter.AdaptResult?): Boolean {
        if (!requiresRetry()) return false
        onUpdate(adapted)
        return requiresRetry()
    }

    override fun retryAdapted(
        environment: HookEnvironment,
        coordinator: FeatureInstallCoordinator
    ) {
        onRetry(environment, coordinator)
    }

    override fun onAdaptationFailed() {
        onFail()
    }
}

internal data class HookEnvironment(
    val processName: String,
    val classLoader: ClassLoader?,
    val hookPoints: HookPointRegistry,
    val registrar: HookRegistrar,
    val logInfo: (String, String) -> Unit,
    val logError: (String, String) -> Unit,
    val reportStatus: (String, String) -> Unit,
    /** 将一次性初始化任务排到 Application.attach 返回后的主线程队列；null = 不主动预解析。 */
    val postToMain: ((() -> Unit) -> Unit)? = null,
    /** 写“我的”页可屏蔽项快照（宿主剪枝时产出，供模块 UI 勾选列表读取）。null = 不启用快照。 */
    /**
     * 面判别位（`MineComponentSnapshotCodec.SURFACE_*`）+ 不可变纯数据；编码和写盘由后台桥承担。
     * 2026-09-04 起由单面扩展为多面：我的页 / 底栏 / 首页 Tab / 首页组件共用这一条通道。
     */
    val writeScanSnapshot: ((String, ScanSnapshotContent) -> Boolean)? = null,
    /**
     * 仅上报功能阶段；宿主桥对每项阶段只保留首次证据，null 时不影响 Hook。禁止传递设置值、
     * 卡片/评论正文、宿主成员名或异常文本。
     */
    val runtimeEvidence: ((String, FeatureRuntimeStage, Int) -> Unit)? = null,
    /** 安装器结束后上报一次结构化结果；诊断异常不能反向影响 Hook 安装链。 */
    val installationEvidence: ((FeatureInstallRecord) -> Unit)? = null,
    val capabilityEvidence: ((String, FeatureInstallResult) -> Unit)? = null,
    val runtimePhase: (() -> Boolean)? = null,
    val rootLogError: ((String, String) -> Unit)? = null,
    val traceDynamicRefresh: Boolean = false
)

internal sealed interface FeatureInstallResult {
    data class Installed(val hookCount: Int = 1, val complete: Boolean = true) : FeatureInstallResult
    data object Unverified : FeatureInstallResult
    data class Skipped(val reason: String) : FeatureInstallResult {
        val reasonCode: FeatureSkipReason = FeatureSkipReason.fromRaw(reason)
    }
}

/** 把存量安装器的有界 reason 字符串收敛为稳定诊断码，不改变原日志和安装分支。 */
internal enum class FeatureSkipReason {
    DISABLED,
    NOT_APPLICABLE_PROCESS,
    NOT_APPLICABLE_HOST,
    MISSING_ADAPTER_POINT,
    MISSING_HOST_STRUCTURE,
    AMBIGUOUS_HOST_STRUCTURE,
    REGISTRATION_FAILED,
    NO_SAFE_HOOK_POINT,
    OTHER;

    companion object {
        fun fromRaw(raw: String): FeatureSkipReason {
            val reason = raw.trim().lowercase().replace('_', '-')
            return when {
                reason == "disabled" || reason.startsWith("no-types-enabled") ||
                    reason.startsWith("no-rules") -> DISABLED
                reason == "non-main-process" -> NOT_APPLICABLE_PROCESS
                reason == "not-applicable-host" -> NOT_APPLICABLE_HOST
                reason.contains("ambiguous") -> AMBIGUOUS_HOST_STRUCTURE
                reason.contains("registration-failed") ||
                    reason.contains("register-failed") -> REGISTRATION_FAILED
                reason.contains("missing-adapter") -> MISSING_ADAPTER_POINT
                reason.startsWith("no-legacy") -> MISSING_HOST_STRUCTURE
                reason.contains("missing") -> MISSING_HOST_STRUCTURE
                reason.contains("no-hook") || reason.contains("hook-point") ->
                    NO_SAFE_HOOK_POINT
                reason.contains("failed") -> REGISTRATION_FAILED
                else -> OTHER
            }
        }
    }
}

internal data class FeatureInstallRecord(
    val id: String,
    val result: FeatureInstallResult?,
    val failure: Throwable?
)

/** 按授权安装顺序隔离功能失败，并为已登记的功能分发适配补装和覆盖回执。 */
internal class FeatureInstallCoordinator(
    private val environment: HookEnvironment
) {
    private val capabilityStatesLock = Any()
    private val capabilityStates = hashMapOf<String, FeatureInstallResult>()
    private val retryablesLock = Any()
    private val retryables = ArrayList<AdaptRetryableInstaller>()

    fun registerRetryable(installer: AdaptRetryableInstaller): AdaptRetryableInstaller {
        synchronized(retryablesLock) {
            if (retryables.none { it === installer }) {
                retryables += installer
            }
        }
        return installer
    }

    fun installAll(installers: Iterable<FeatureInstaller>): List<FeatureInstallRecord> =
        installers.map { installer ->
            if (installer is AdaptRetryableInstaller) {
                registerRetryable(installer)
            }
            val capabilityLock = Any()
            val reported = hashSetOf<String>()
            val installedPhase = java.util.concurrent.atomic.AtomicBoolean(false)
            val planned = runCatching { installer.capabilityIds.toSet() }.getOrDefault(emptySet())
            val baseLogError = environment.rootLogError ?: environment.logError
            val scoped = environment.copy(
                registrar = FeatureScopedRegistrar(environment.registrar, installer.id),
                runtimePhase = { installedPhase.get() },
                rootLogError = baseLogError,
                logError = { key, message ->
                    if (installedPhase.get()) environment.reportRuntimeEvidence(installer.id, FeatureRuntimeStage.ERROR)
                    baseLogError(key, message)
                },
                capabilityEvidence = { id, result ->
                if (id in planned) synchronized(capabilityLock) {
                    synchronized(capabilityStatesLock) {
                        capabilityStates[id] = result
                    }
                    reported += id
                    environment.installationEvidence?.invoke(FeatureInstallRecord(id, result, null))
                }
            })
            val record = runCatching { StartupTrace.measure("feature.${installer.id}") { installer.install(scoped) } }
                .fold(
                    onSuccess = { result ->
                        FeatureInstallRecord(installer.id, result, failure = null)
                    },
                    onFailure = { throwable ->
                        environment.logError(
                            "feature_installer_${installer.id}",
                            "[BIL] 功能安装器 ${installer.id} 失败，已隔离并继续: $throwable"
                        )
                        FeatureInstallRecord(installer.id, result = null, failure = throwable)
                    }
                )
            runCatching { environment.installationEvidence?.invoke(record) }
                .onFailure { throwable ->
                    environment.logError(
                        "feature_diagnostics_${installer.id}",
                        "[BIL] 功能安装诊断上报失败，业务 Hook 状态不受影响: $throwable"
                    )
                }
            for (id in planned) {
                // A group-wide failure before completion blocks its remaining declared paths.
                // A successful parent NEVER supplies success for an unverified leaf.
                // Re-entrant retries preserve prior Installed siblings monotonically without upgrading Unverified/Skipped.
                synchronized(capabilityLock) {
                    if (id !in reported) {
                        val preserveInstalled = synchronized(capabilityStatesLock) {
                            capabilityStates[id] is FeatureInstallResult.Installed
                        }
                        if (!preserveInstalled) {
                            val outcome = when (val result = record.result) {
                                is FeatureInstallResult.Skipped -> result
                                else -> FeatureInstallResult.Unverified
                            }
                            if (record.failure == null) {
                                synchronized(capabilityStatesLock) {
                                    if (capabilityStates[id] !is FeatureInstallResult.Installed) {
                                        capabilityStates[id] = outcome
                                    }
                                }
                            }
                            runCatching {
                                environment.installationEvidence?.invoke(
                                    if (record.failure != null) FeatureInstallRecord(id, null, record.failure)
                                    else FeatureInstallRecord(id, outcome, null)
                                )
                            }
                        }
                    }
                }
            }
            installedPhase.set(true)
            record
        }

    /**
     * 统一分发后台版本适配完成/失败后的增量重试，保持原注册顺序与双阶段检查：
     * 先在当前回调隔离收集需要重装的项，再在主线程二次复核 [AdaptRetryableInstaller.isAdaptationRetryPending]
     * 后执行；单个安装器异常不会阻断后续安装器或宿主线程。
     */
    fun retryAdapted(adapted: VersionAdapter.AdaptResult?, ok: Boolean = true) {
        val snapshot = synchronized(retryablesLock) { retryables.toList() }
        if (!ok) {
            for (retryable in snapshot) {
                runCatching { retryable.onAdaptationFailed() }.onFailure { throwable ->
                    environment.logError(
                        "feature_adapt_fail_${retryable.id}",
                        "[BIL] 功能适配失败收尾 ${retryable.id} 异常，已隔离: $throwable"
                    )
                }
            }
            return
        }
        val pending = ArrayList<AdaptRetryableInstaller>()
        for (retryable in snapshot) {
            val shouldRetry = runCatching { retryable.prepareAdaptedRetry(adapted) }
                .onFailure { throwable ->
                    environment.logError(
                        "feature_adapt_prepare_${retryable.id}",
                        "[BIL] 功能重适配准备 ${retryable.id} 异常，已隔离: $throwable"
                    )
                }
                .getOrDefault(false)
            if (shouldRetry) pending += retryable
        }
        if (pending.isEmpty()) return
        val postToMain = environment.postToMain
        if (postToMain == null) {
            for (retryable in pending) {
                runCatching { retryable.onAdaptationFailed() }.onFailure { throwable ->
                    environment.logError(
                        "feature_adapt_nomain_${retryable.id}",
                        "[BIL] 功能无主线程队列收尾 ${retryable.id} 异常，已隔离: $throwable"
                    )
                }
            }
            return
        }
        postToMain.invoke {
            for (retryable in pending) {
                runCatching {
                    if (retryable.isAdaptationRetryPending) {
                        retryable.retryAdapted(environment, this@FeatureInstallCoordinator)
                    }
                }.onFailure { throwable ->
                    environment.logError(
                        "feature_adapt_retry_${retryable.id}",
                        "[BIL] 功能重适配执行 ${retryable.id} 异常，已隔离并继续: $throwable"
                    )
                }
            }
        }
    }
}

/** Installation-time only; evidence collection failures must not affect business hooks. */
internal fun HookEnvironment.reportCapability(id: String, result: FeatureInstallResult) {
    runCatching { capabilityEvidence?.invoke(id, result) }
}

/** Call with the leaf's own prerequisites, not the overall parent's success flag. */
internal fun HookEnvironment.reportCapabilityCoverage(
    id: String,
    ready: Boolean,
    installedPaths: Int,
    expectedPaths: Int
) {
    reportCapability(id, when {
        !ready -> FeatureInstallResult.Skipped("missing-capability-dependency")
        installedPaths <= 0 -> FeatureInstallResult.Skipped("registration-failed")
        else -> FeatureInstallResult.Installed(installedPaths, installedPaths >= expectedPaths && expectedPaths > 0)
    })
}

/** Bound once during installation; maps shared helper evidence to its actual leaf. */
internal fun HookEnvironment.forCapabilityRuntime(id: String): HookEnvironment {
    val scopedRegistrar = FeatureScopedRegistrar(registrar.rootRegistrar, id)
    val baseLogError = rootLogError ?: logError
    val sink = runtimeEvidence ?: return copy(
        registrar = scopedRegistrar,
        rootLogError = baseLogError,
        logError = baseLogError
    )
    return copy(
        registrar = scopedRegistrar,
        runtimeEvidence = { _, stage, count -> sink(id, stage, count) },
        rootLogError = baseLogError,
        logError = { key, message ->
            if (runtimePhase?.invoke() == true) reportRuntimeEvidence(id, FeatureRuntimeStage.ERROR)
            baseLogError(key, message)
        }
    )
}

internal class FunctionalFeatureInstaller(
    override val id: String,
    private val action: (HookEnvironment) -> FeatureInstallResult
) : FeatureInstaller {
    override fun install(environment: HookEnvironment): FeatureInstallResult = action(environment)
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGpuCapabilities
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGpuProbeResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameInterpolationMode
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong

/**
 * 一次单飞插帧插件状态与 GPU 能力探测波次请求。
 *
 * @property token 单调递增的代次令牌；每次启动新波次或 [FramePluginProbeCoordinator.invalidate] 都会推进代次。
 * @property forceProbe 为 `true` 时强制跳过 [com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGpuCapabilityProbe] 缓存重探。
 */
internal data class FramePluginProbeRequest(
    val token: Long,
    val forceProbe: Boolean
)

/**
 * 播放页插帧设置区的不可变 UI 探测快照。
 */
internal data class FramePluginProbeUiState(
    val pluginSnapshot: MediaPluginStatusSnapshot? = null,
    val capabilities: FrameGpuCapabilities? = null,
    val probeResult: FrameGpuProbeResult? = null,
    val probeFinished: Boolean = false,
    val preservedPreviousCapabilities: Boolean = false,
    val lastTransientError: String? = null
)

/**
 * 单飞波次收敛结果；调用方应在锁外根据 [accepted] 渲染 [state]，并在 [nextRequest] 非空时立即续派合并刷新。
 */
internal data class FramePluginProbeCompletion(
    val accepted: Boolean,
    val state: FramePluginProbeUiState,
    val nextRequest: FramePluginProbeRequest? = null
)

/**
 * 播放页「视频插帧」插件状态与本地 GPU 能力探测的单飞合并状态机（纯 Kotlin，无 Android View 强依赖）：
 * - 在途期间收到的重复刷新合并至 `pendingRefresh` / `pendingForceProbe`（只升级不降级），当前波次结束后自动续派；
 * - [invalidate] 递增 [generation] 并清空在途/挂起槽位，确保旧代次可通过 [isCurrent] 提前剪枝，且晚到回调无法覆盖新代次状态；
 * - [submitWithGuard] 严格校验后台提交返回的 `Boolean`（`false` 或抛异常时立即复位 `inFlight = false`，杜绝永久卡死）；
 * - 同一 `provider` 实例发生瞬态失败（`inspectError` / `TransientFailure` / 瞬态 QCOM 库缺失）时保留已有有效 [FrameGpuCapabilities]，
 *   不破坏既有可用态；插件真正停用/卸载/隔离/重启需求或切换 `provider` 时则如实切换，绝不伪造旧能力。
 */
internal class FramePluginProbeCoordinator(
    initialCapabilities: FrameGpuCapabilities? = null,
    initialProvider: Any? = null
) {
    private val stateLock = Any()
    private val generation = AtomicLong(0L)
    private var inFlight = false
    private var activeToken = 0L
    private var pendingRefresh = false
    private var pendingForceProbe = false
    private var lastProviderRef: WeakReference<Any>? = initialProvider
        ?.takeIf { initialCapabilities != null }
        ?.let(::WeakReference)
    private var uiState: FramePluginProbeUiState = initialCapabilities?.let { caps ->
        val initialResult = if (FrameInterpolationMode.supportedCandidates(caps).isEmpty()) {
            FrameGpuProbeResult.HardwareUnsupported(caps)
        } else {
            FrameGpuProbeResult.Ready(caps)
        }
        FramePluginProbeUiState(
            capabilities = caps,
            probeResult = initialResult,
            probeFinished = true
        )
    } ?: FramePluginProbeUiState()

    fun currentGeneration(): Long = generation.get()

    fun isCurrent(token: Long): Boolean = token != 0L && token == generation.get()

    fun isInFlight(): Boolean = synchronized(stateLock) { inFlight }

    fun hasPendingRefresh(): Boolean = synchronized(stateLock) { pendingRefresh }

    fun currentState(): FramePluginProbeUiState = synchronized(stateLock) { uiState }

    /**
     * 申请开启一次探测波次；若当前已有波次在途，则返回 `null` 并将本次意图合并到待续派槽位。
     */
    fun requestRefresh(forceProbe: Boolean = false): FramePluginProbeRequest? = synchronized(stateLock) {
        if (inFlight) {
            pendingRefresh = true
            if (forceProbe) {
                pendingForceProbe = true
            }
            return null
        }
        val token = generation.incrementAndGet()
        inFlight = true
        activeToken = token
        pendingRefresh = false
        pendingForceProbe = false
        FramePluginProbeRequest(token = token, forceProbe = forceProbe)
    }

    /**
     * 生命周期停止/视图解绑时作废当前波次并推进代次；保留最后一次稳定 [uiState] 供恢复展示与同 provider 瞬态保护。
     */
    fun invalidate(): Long = synchronized(stateLock) {
        inFlight = false
        activeToken = 0L
        pendingRefresh = false
        pendingForceProbe = false
        generation.incrementAndGet()
    }

    /**
     * 受护提交后台任务：执行前先验 [isCurrent] 早剪枝；当 [submit] 返回 `false` 或同步抛异常时自动调用
     * [onSubmitRejected] 复位 `inFlight = false`，杜绝执行器拒绝后永远卡在在途态。
     */
    fun submitWithGuard(
        token: Long,
        submit: (() -> Unit) -> Boolean,
        errorReason: String = "executor_rejected",
        onRejected: ((FramePluginProbeCompletion) -> Unit)? = null,
        task: () -> Unit
    ): Boolean {
        if (!isCurrent(token)) return false
        val accepted = try {
            submit {
                if (!isCurrent(token)) return@submit
                task()
            }
        } catch (t: Throwable) {
            val reason = t.javaClass.simpleName.ifBlank { errorReason }
            val completion = onSubmitRejected(token, reason)
            if (completion.accepted) {
                onRejected?.invoke(completion)
            }
            throw t
        }
        if (!accepted) {
            val completion = onSubmitRejected(token, errorReason)
            if (completion.accepted) {
                onRejected?.invoke(completion)
            }
        }
        return accepted
    }

    /**
     * 后台执行器拒绝提交时的兜底收敛：清空在途与挂起槽位（防止对已关闭执行器死循环重试），
     * 并保留既有有效能力或输出可重试的 [FrameGpuProbeResult.TransientFailure]。
     */
    fun onSubmitRejected(
        token: Long,
        errorReason: String = "executor_rejected"
    ): FramePluginProbeCompletion = synchronized(stateLock) {
        if (token == 0L || token != activeToken || token != generation.get()) {
            return FramePluginProbeCompletion(accepted = false, state = uiState, nextRequest = null)
        }
        inFlight = false
        activeToken = 0L
        pendingRefresh = false
        pendingForceProbe = false
        val reason = errorReason.ifBlank { "executor_rejected" }
        uiState = if (hasValidCachedReadyLocked()) {
            uiState.copy(
                probeFinished = true,
                preservedPreviousCapabilities = true,
                lastTransientError = reason
            )
        } else {
            uiState.copy(
                capabilities = null,
                probeResult = FrameGpuProbeResult.TransientFailure(reason),
                probeFinished = true,
                preservedPreviousCapabilities = false,
                lastTransientError = reason
            )
        }
        FramePluginProbeCompletion(accepted = true, state = uiState, nextRequest = null)
    }

    /**
     * 正常收敛一次波次的插件状态与 GPU 探测结果，并在存在合并刷新时返回下一波 [FramePluginProbeRequest]。
     */
    fun complete(
        token: Long,
        pluginSnapshot: MediaPluginStatusSnapshot,
        probeResult: FrameGpuProbeResult?,
        provider: Any? = null
    ): FramePluginProbeCompletion = synchronized(stateLock) {
        if (token == 0L || token != activeToken || token != generation.get()) {
            return FramePluginProbeCompletion(accepted = false, state = uiState, nextRequest = null)
        }
        uiState = mergeResultLocked(
            pluginSnapshot = pluginSnapshot,
            probeResult = probeResult,
            provider = provider
        )
        val next = finishWaveLocked()
        FramePluginProbeCompletion(accepted = true, state = uiState, nextRequest = next)
    }

    /**
     * 波次执行阶段抛出未预期异常时的瞬态收敛，复位在途态并在存在合并刷新时续派下一波。
     */
    fun fail(
        token: Long,
        errorReason: String,
        pluginSnapshot: MediaPluginStatusSnapshot? = null,
        provider: Any? = null
    ): FramePluginProbeCompletion = synchronized(stateLock) {
        if (token == 0L || token != activeToken || token != generation.get()) {
            return FramePluginProbeCompletion(accepted = false, state = uiState, nextRequest = null)
        }
        val effectiveSnapshot = pluginSnapshot ?: uiState.pluginSnapshot
        val reason = errorReason.ifBlank { "probe_failed" }
        uiState = mergeTransientFailureLocked(
            pluginSnapshot = effectiveSnapshot,
            reason = reason,
            provider = provider
        )
        val next = finishWaveLocked()
        FramePluginProbeCompletion(accepted = true, state = uiState, nextRequest = next)
    }

    private fun mergeResultLocked(
        pluginSnapshot: MediaPluginStatusSnapshot,
        probeResult: FrameGpuProbeResult?,
        provider: Any?
    ): FramePluginProbeUiState {
        if (pluginSnapshot.isTransientError) {
            return mergeTransientFailureLocked(
                pluginSnapshot = pluginSnapshot,
                reason = pluginSnapshot.inspectError.orEmpty().ifBlank { "inspect_error" },
                provider = provider
            )
        }
        if (!pluginSnapshot.allowsFeatureSelection) {
            lastProviderRef = null
            return FramePluginProbeUiState(
                pluginSnapshot = pluginSnapshot,
                capabilities = null,
                probeResult = probeResult ?: FrameGpuProbeResult.PluginUnavailable(pluginSnapshot.state.name),
                probeFinished = true,
                preservedPreviousCapabilities = false,
                lastTransientError = null
            )
        }
        return when (probeResult) {
            is FrameGpuProbeResult.Ready -> {
                val sameProvider = isSameProviderLocked(provider)
                val previousCaps = uiState.capabilities
                val incomingCaps = probeResult.capabilities
                val transientQcomDowngrade = sameProvider &&
                    previousCaps != null &&
                    previousCaps.qcomMotionSupported &&
                    incomingCaps.qcomBlockMatch &&
                    !incomingCaps.qcomLibraryReady
                if (transientQcomDowngrade) {
                    uiState.copy(
                        pluginSnapshot = pluginSnapshot,
                        probeFinished = true,
                        preservedPreviousCapabilities = true,
                        lastTransientError = "transient_qcom_library_miss"
                    )
                } else {
                    lastProviderRef = provider?.let(::WeakReference)
                    FramePluginProbeUiState(
                        pluginSnapshot = pluginSnapshot,
                        capabilities = incomingCaps,
                        probeResult = probeResult,
                        probeFinished = true,
                        preservedPreviousCapabilities = false,
                        lastTransientError = null
                    )
                }
            }
            is FrameGpuProbeResult.HardwareUnsupported -> {
                lastProviderRef = provider?.let(::WeakReference)
                FramePluginProbeUiState(
                    pluginSnapshot = pluginSnapshot,
                    capabilities = probeResult.capabilities,
                    probeResult = probeResult,
                    probeFinished = true,
                    preservedPreviousCapabilities = false,
                    lastTransientError = null
                )
            }
            is FrameGpuProbeResult.RestartRequired -> {
                lastProviderRef = null
                FramePluginProbeUiState(
                    pluginSnapshot = pluginSnapshot,
                    capabilities = null,
                    probeResult = probeResult,
                    probeFinished = true,
                    preservedPreviousCapabilities = false,
                    lastTransientError = null
                )
            }
            is FrameGpuProbeResult.PluginUnavailable -> {
                lastProviderRef = null
                FramePluginProbeUiState(
                    pluginSnapshot = pluginSnapshot,
                    capabilities = null,
                    probeResult = probeResult,
                    probeFinished = true,
                    preservedPreviousCapabilities = false,
                    lastTransientError = null
                )
            }
            is FrameGpuProbeResult.TransientFailure -> mergeTransientFailureLocked(
                pluginSnapshot = pluginSnapshot,
                reason = probeResult.reason,
                provider = provider
            )
            null -> mergeTransientFailureLocked(
                pluginSnapshot = pluginSnapshot,
                reason = "probe_result_missing",
                provider = provider
            )
        }
    }

    private fun mergeTransientFailureLocked(
        pluginSnapshot: MediaPluginStatusSnapshot?,
        reason: String,
        provider: Any?
    ): FramePluginProbeUiState {
        val sameProvider = isSameProviderLocked(provider)
        return if (sameProvider && hasValidCachedReadyLocked()) {
            uiState.copy(
                pluginSnapshot = pluginSnapshot,
                probeFinished = true,
                preservedPreviousCapabilities = true,
                lastTransientError = reason
            )
        } else {
            if (!sameProvider) {
                lastProviderRef = null
            }
            FramePluginProbeUiState(
                pluginSnapshot = pluginSnapshot,
                capabilities = null,
                probeResult = FrameGpuProbeResult.TransientFailure(reason),
                probeFinished = true,
                preservedPreviousCapabilities = false,
                lastTransientError = reason
            )
        }
    }

    private fun isSameProviderLocked(provider: Any?): Boolean {
        if (provider == null) return false
        val previous = lastProviderRef?.get() ?: return false
        return previous === provider
    }

    private fun hasValidCachedReadyLocked(): Boolean =
        uiState.capabilities != null && uiState.probeResult is FrameGpuProbeResult.Ready

    private fun finishWaveLocked(): FramePluginProbeRequest? {
        if (pendingRefresh) {
            val nextForce = pendingForceProbe
            pendingRefresh = false
            pendingForceProbe = false
            val nextToken = generation.incrementAndGet()
            inFlight = true
            activeToken = nextToken
            return FramePluginProbeRequest(token = nextToken, forceProbe = nextForce)
        }
        inFlight = false
        activeToken = 0L
        return null
    }
}

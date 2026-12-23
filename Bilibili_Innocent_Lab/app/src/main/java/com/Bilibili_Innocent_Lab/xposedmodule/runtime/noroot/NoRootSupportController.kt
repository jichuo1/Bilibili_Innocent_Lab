// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsAuthorizationCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsDecision
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsPendingCompletion
import io.github.jichuo1.meguviz.android.extensions.versionCodeCompat
import io.github.jichuo1.meguviz.android.extensions.AndroidVersion
import java.util.concurrent.CountDownLatch
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.PublicationAuthorityStore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** 模块设置进程的单飞协调器；无定时轮询，不持有 Activity 或 View。 */
internal object NoRootSupportController {
    private const val DEFAULT_RESTART_FLUSH_TIMEOUT_MS = 4_000L
    private const val FLIGHT_WATCHDOG_TIMEOUT_MS = 7_000L
    private const val SETTINGS_SYNC_DEBOUNCE_MS = 1_000L

    enum class FlushResult {
        SUCCESS,
        FAILED,
        TIMED_OUT
    }

    private enum class TermsSettlement(val failureCode: String?) {
        SETTLED(null),
        NOT_AUTHORIZED("terms_not_authorized"),
        STALE("terms_state_changed"),
        LOCAL_WRITE_FAILED("terms_local_write_failed")
    }

    private val requestGeneration = AtomicLong(0L)
    private val syncFlights =
        NoRootSyncFlightRegistry<NPatchRemoteGateway.SyncResult>()
    private val flightWatchdogs = ConcurrentHashMap<
        NoRootSyncFlightRegistry.Token,
        ScheduledFuture<*>
        >()
    /**
     * 独立线程：[synchronize] 的头一段要读写 AtomicFile，不能占用 7 秒看门狗那条线程，
     * 否则慢盘会顺延看门狗触发。1 秒足够合并一次批量导入/连拨开关，又不至于让用户
     * 改完立刻切去宿主时落后于 onPause 同步太多（两者撞车会被单飞合并）。
     */
    private val settingsSyncDebouncer by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        TrailingDebouncer(
            ScheduledThreadPoolExecutor(1) { runnable ->
                Thread(runnable, "BIL-NPatch-SettingsSync").apply { isDaemon = true }
            }.apply {
                setRemoveOnCancelPolicy(true)
                executeExistingDelayedTasksAfterShutdownPolicy = false
            },
            SETTINGS_SYNC_DEBOUNCE_MS
        )
    }

    private val watchdogExecutor by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ScheduledThreadPoolExecutor(
            1
        ) { runnable ->
            Thread(runnable, "BIL-NPatch-Watchdog").apply { isDaemon = true }
        }.apply {
            setRemoveOnCancelPolicy(true)
            executeExistingDelayedTasksAfterShutdownPolicy = false
        }
    }

    /**
     * 设置一改就（去抖后）同步 NPatch 快照。
     *
     * NPatch 选中时标准发布器被故意短路（`RemoteHookConfigStore`：`NPatch selected`），它的
     * 设置变更监听因此不再产生任何发布；而生命周期同步只发生在设置页 onResume/onPause。
     * 模块停在前台（分屏/悬浮窗并排宿主、或开着设置页直接去看宿主）时，改动就一直不进
     * NPatch Remote Store（2026-09-30 TB320FC 实测：前台停留后偏好已变、快照 revision 不动）。
     *
     * 只补触发，不改同步本身：仍走 [beginSynchronization] + [synchronize]，单飞、迟到回调
     * 与熔断的既有约束都不变；与 onPause 同步撞车时由 [NoRootSyncFlightRegistry] 合并。
     * 未选免 Root 时只读一次内存里的布尔就返回，监听线程上不做 I/O。
     */
    fun requestSyncAfterSettingsChange(context: Context, bridge: SharedPreferences) {
        val appContext = context.applicationContext ?: context
        if (!NoRootSupportStore.isDesiredEnabled(appContext)) return
        settingsSyncDebouncer.request {
            runCatching {
                // 与 onPause 的 `userTermsDecision.isAuthorized` 同口径：条款未授权不发布。
                if (!UserTermsConsentStore.readStateOrInitialize(appContext).decision.isAuthorized) {
                    return@runCatching
                }
                val generation = beginSynchronization(appContext) ?: return@runCatching
                synchronize(appContext, bridge, generation)
            }
        }
    }

    /**
     * 只提交用户意图并使旧同步回调失效；开启后的快照构造与 Binder 同步由调用方
     * 随后放到后台执行。这样快速开关时，最后一次 UI 操作始终拥有最终决定权。
     */
    fun setDesiredEnabled(context: Context, enabled: Boolean): Boolean =
        UserTermsConsentStore.withAuthorityLock { setDesiredEnabledLocked(context, enabled) }

    private fun setDesiredEnabledLocked(
        context: Context,
        enabled: Boolean
    ): Boolean {
        val appContext = context.applicationContext
        if (enabled && AndroidVersion.isLessThan(AndroidVersion.P)) {
            return false
        }
        val intentGeneration = requestGeneration.incrementAndGet()
        val canceledListeners = syncFlights.cancelAll()
        cancelAllWatchdogs()
        if (!enabled) {
            val disabled = NoRootSupportStore.disable(appContext)
            if (!disabled) {
                NoRootSupportStore.updateSyncState(
                    appContext,
                    NoRootSupportStore.SyncState.ERROR,
                    detail = "disable_snapshot_write_failed",
                    stillCurrent = { requestGeneration.get() == intentGeneration }
                )
            } else {
                // 目标启动权威通道已经使用本地 tombstone；这里再尽力清理 NPatch
                // Remote Store，避免未来版本读取到历史 enabled=true。
                NoRootSupportStore.readSnapshot(appContext)
                    ?.takeUnless { it.enabled }
                    ?.let { tombstone ->
                        enqueueRemoteSync(
                            context = appContext,
                            snapshot = tombstone,
                            generation = intentGeneration,
                            decision = requestedTermsDecision(appContext),
                            // B1：tombstone 写不进去不能再当没发生过。授权端点的总开关门禁
                            // 与不可授权文档已经挡住宿主，这里至少把失败记进日志，便于排查。
                            resultHandler = { result ->
                                if (result !is NPatchRemoteGateway.SyncResult.Success) {
                                    Log.w(
                                        "BilibiliInnocentLab",
                                        "[BIL] 免 Root 关闭后 tombstone 同步未确认: $result"
                                    )
                                }
                            },
                            listener = null
                        )
                    }
            }
            notifyListeners(canceledListeners, result = null)
            return disabled
        }
        if (!NoRootSupportStore.setDesiredEnabled(appContext, enabled = true)) {
            notifyListeners(canceledListeners, result = null)
            return false
        }
        NoRootSupportStore.updateSyncState(
            appContext,
            NoRootSupportStore.SyncState.CHECKING,
            stillCurrent = { requestGeneration.get() == intentGeneration }
        )
        notifyListeners(canceledListeners, result = null)
        return true
    }

    /**
     * 同步读取当前用户意图代次。生命周期刷新不会生成新代次，避免相同内容的
     * onResume/onPause 调用互相作废；只有用户切换免 Root 意图才递增代次。
     */
    internal fun isCurrentGeneration(generation: Long): Boolean = requestGeneration.get() == generation

    fun beginSynchronization(context: Context): Long? {
        val appContext = context.applicationContext
        if (!NoRootSupportStore.isDesiredEnabled(appContext) ||
            AndroidVersion.isLessThan(AndroidVersion.P)
        ) return null
        val generation = requestGeneration.get()
        val currentState = NoRootSupportStore.readStatus(appContext).syncState
        if (currentState != NoRootSupportStore.SyncState.SYNCING &&
            currentState != NoRootSupportStore.SyncState.ACTIVE &&
            currentState != NoRootSupportStore.SyncState.RESTART_REQUIRED
        ) {
            NoRootSupportStore.updateSyncState(
                appContext,
                NoRootSupportStore.SyncState.CHECKING,
                stillCurrent = { requestGeneration.get() == generation }
            )
        }
        return generation
    }

    fun synchronize(
        context: Context,
        bridge: SharedPreferences,
        generation: Long? = null,
        onFinished: (() -> Unit)? = null
    ) {
        synchronizeDirect(context, bridge, generation) { onFinished?.invoke() }
    }

    private fun synchronizeDirect(
        context: Context,
        bridge: SharedPreferences,
        generation: Long? = null,
        onFinished: () -> Unit
    ) {
        val appContext = context.applicationContext
        if (!NoRootSupportStore.isDesiredEnabled(appContext) ||
            AndroidVersion.isLessThan(AndroidVersion.P)
        ) {
            onFinished()
            return
        }
        val activeGeneration = generation ?: beginSynchronization(appContext) ?: run {
            onFinished()
            return
        }
        if (requestGeneration.get() != activeGeneration) {
            onFinished()
            return
        }
        val snapshot = runCatching {
            NoRootSupportStore.upsertEnabledSnapshot(appContext, bridge)
        }.getOrNull()
        if (snapshot == null) {
            if (requestGeneration.get() != activeGeneration ||
                !NoRootSupportStore.isDesiredEnabled(appContext)
            ) {
                onFinished()
                return
            }
            NoRootSupportStore.updateSyncState(
                appContext,
                NoRootSupportStore.SyncState.ERROR,
                detail = "snapshot_write_failed",
                stillCurrent = { requestGeneration.get() == activeGeneration }
            )
            onFinished()
            return
        }
        if (requestGeneration.get() != activeGeneration ||
            !NoRootSupportStore.isDesiredEnabled(appContext)
        ) {
            onFinished()
            return
        }
        val attemptedDecision = requestedTermsDecision(appContext)
        val localReady = UserTermsConsentStore.withAuthorityLock {
            val publication = PublicationAuthorityStore.current(appContext)
            publication?.noRootRevision == snapshot.revision && publication.decision.isAuthorized &&
                requestGeneration.get() == activeGeneration &&
                NoRootSupportStore.isDesiredEnabled(appContext)
        }
        if (!localReady) {
            NoRootSupportStore.updateSyncState(appContext, NoRootSupportStore.SyncState.ERROR,
                snapshot.revision, "direct_publication_unavailable",
                stillCurrent = { requestGeneration.get() == activeGeneration })
            onFinished()
            return
        }
        NoRootSupportStore.updateSyncState(appContext, successfulSyncState(appContext, snapshot),
            snapshot.revision, "module_direct_ready",
            stillCurrent = { requestGeneration.get() == activeGeneration })
        // 本地文档落盘即可交还界面；Manager 仅作可选镜像，不等待它来判断直达就绪。
        onFinished()
        enqueueRemoteSync(
            context = appContext,
            snapshot = snapshot,
            generation = activeGeneration,
            decision = attemptedDecision,
            resultHandler = { result ->
                applyEnabledSyncResult(
                    appContext = appContext,
                    snapshot = snapshot,
                    activeGeneration = activeGeneration,
                    attemptedDecision = attemptedDecision,
                    result = result
                )
            },
            listener = null
        )
    }

    /**
     * 打开宿主应用详情前的有界落盘屏障。开启态确保当前 revision 的直达文档已落盘；
     * 关闭态确保更高 revision 的 tombstone 已写入。失败或超时也会明确回调，绝不阻塞 UI。
     */
    fun flushBeforeRestart(
        context: Context,
        bridge: SharedPreferences,
        timeoutMillis: Long = DEFAULT_RESTART_FLUSH_TIMEOUT_MS,
        onFinished: (FlushResult) -> Unit
    ) {
        val appContext = context.applicationContext
        val boundedTimeout = timeoutMillis.coerceIn(1L, 30_000L)
        Thread({
            val generation = requestGeneration.get()
            val expectedEnabled = NoRootSupportStore.isDesiredEnabled(appContext)
            val deadlineNanos = System.nanoTime() +
                TimeUnit.MILLISECONDS.toNanos(boundedTimeout)
            val result = if (expectedEnabled) {
                flushEnabledUntilStable(appContext, bridge, generation, deadlineNanos)
            } else {
                flushDisabledSnapshot(appContext, generation, deadlineNanos)
            }
            runCatching { onFinished(result) }
        }, "InnocentLab-NoRootFlush").apply { isDaemon = true }.start()
    }

    /** 本地持久化与身份复读共用总截止时间，不等待可选的 Manager 镜像。 */
    private fun flushEnabledUntilStable(
        appContext: Context,
        bridge: SharedPreferences,
        generation: Long,
        deadlineNanos: Long
    ): FlushResult {
        if (AndroidVersion.isLessThan(AndroidVersion.P)) return FlushResult.FAILED
        while (System.nanoTime() < deadlineNanos) {
            val result = UserTermsConsentStore.withAuthorityLock {
                if (requestGeneration.get() != generation || !NoRootSupportStore.isDesiredEnabled(appContext)) {
                    return@withAuthorityLock FlushResult.FAILED
                }
                val snapshot = NoRootSupportStore.upsertEnabledSnapshot(appContext, bridge)
                    ?: return@withAuthorityLock FlushResult.FAILED
                val publication = PublicationAuthorityStore.current(appContext)
                    ?.takeIf { it.decision.isAuthorized && it.noRootRevision == snapshot.revision }
                    ?: return@withAuthorityLock FlushResult.FAILED
                // 设置可能在构造文档时变化。身份和快照都匹配才允许重启，否则在原截止时间内重试。
                if (!PublicationAuthorityStore.matches(appContext, publication)) return@withAuthorityLock null
                if (!acceptsFlushCompletion(appContext, generation, true, snapshot.revision, true)) {
                    return@withAuthorityLock FlushResult.FAILED
                }
                NoRootSupportStore.updateSyncState(appContext, successfulSyncState(appContext, snapshot),
                    snapshot.revision, "module_direct_ready",
                    stillCurrent = { requestGeneration.get() == generation })
                FlushResult.SUCCESS
            }
            if (System.nanoTime() >= deadlineNanos) return FlushResult.TIMED_OUT
            if (result != null) return result
        }
        return FlushResult.TIMED_OUT
    }

    private fun flushDisabledSnapshot(
        appContext: Context,
        generation: Long,
        deadlineNanos: Long
    ): FlushResult = UserTermsConsentStore.withAuthorityLock {
        if (requestGeneration.get() != generation || NoRootSupportStore.isDesiredEnabled(appContext)) {
            return@withAuthorityLock FlushResult.FAILED
        }
        if (System.nanoTime() >= deadlineNanos) return@withAuthorityLock FlushResult.TIMED_OUT
        val tombstone = NoRootSupportStore.ensureDisabledSnapshot(appContext)
            ?: return@withAuthorityLock FlushResult.FAILED
        if (System.nanoTime() >= deadlineNanos) return@withAuthorityLock FlushResult.TIMED_OUT
        if (acceptsFlushCompletion(appContext, generation, false, tombstone.revision, true)) {
            FlushResult.SUCCESS
        } else FlushResult.FAILED
    }

    private fun acceptsFlushCompletion(
        appContext: Context,
        generation: Long,
        expectedEnabled: Boolean,
        expectedRevision: Long,
        directWriteConfirmed: Boolean
    ): Boolean {
        val snapshot = NoRootSupportStore.readSnapshot(appContext)
        return NoRootRestartFlushGuard.accepts(
            generationMatches = requestGeneration.get() == generation,
            desiredEnabled = NoRootSupportStore.isDesiredEnabled(appContext),
            expectedEnabled = expectedEnabled,
            snapshotEnabled = snapshot?.enabled,
            snapshotRevision = snapshot?.revision ?: 0L,
            expectedRevision = expectedRevision,
            remoteWriteConfirmed = false,
            directWriteConfirmed = directWriteConfirmed
        )
    }
    private fun enqueueRemoteSync(
        context: Context,
        snapshot: NoRootConfigSnapshot,
        generation: Long,
        decision: UserTermsDecision,
        resultHandler: (NPatchRemoteGateway.SyncResult) -> Unit,
        listener: ((NPatchRemoteGateway.SyncResult?) -> Unit)?
    ) {
        // embed 的 Remote Store 属于宿主 UID；独立设置 App 只发布自己的当前直达文档。
        if (NPatchRuntimeProfiles.read(context).mode == NPatchMode.EMBEDDED) {
            listener?.let { notifyListeners(listOf(it), result = null) }
            return
        }
        val key = NoRootSyncFlightRegistry.Key(
            intentGeneration = generation,
            snapshotRevision = snapshot.revision,
            enabled = snapshot.enabled,
            termsDecision = decision
        )
        val stillCurrent = {
            requestGeneration.get() == generation &&
                NoRootSupportStore.isDesiredEnabled(context) == snapshot.enabled &&
                NoRootSupportStore.readSnapshot(context)?.let { current ->
                    current.enabled == snapshot.enabled && current.revision == snapshot.revision
                } == true
        }
        if (!runCatching(stillCurrent).getOrDefault(false)) {
            listener?.let { notifyListeners(listOf(it), result = null) }
            return
        }

        val registration = syncFlights.register(key, resultHandler, listener)
        notifyListeners(registration.displacedListeners, result = null)
        if (!registration.startsFlight) return
        val token = registration.token
        registration.displacedToken?.let(::cancelWatchdog)
        flightWatchdogs[token] = watchdogExecutor.schedule(
            { completeFlight(token, NPatchRemoteGateway.SyncResult.ConnectionTimeout) },
            FLIGHT_WATCHDOG_TIMEOUT_MS,
            TimeUnit.MILLISECONDS
        )
        if (!syncFlights.isCurrent(token) ||
            !runCatching(stillCurrent).getOrDefault(false)
        ) {
            cancelWatchdog(token)
            notifyListeners(syncFlights.cancel(token), result = null)
            return
        }

        runCatching {
            NPatchRemoteGateway.syncAsync(
                context = context,
                snapshot = snapshot,
                decision = decision,
                stillCurrent = {
                    syncFlights.isCurrent(token) &&
                        runCatching(stillCurrent).getOrDefault(false)
                }
            ) { result, identity ->
                UserTermsConsentStore.withAuthorityLock {
                    val current = com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.PublicationAuthorityStore.current(context)?.identity
                    val checked = if (result == NPatchRemoteGateway.SyncResult.Success && (identity == null || identity != current))
                        NPatchRemoteGateway.SyncResult.Failure("stale_publication") else result
                    completeFlight(token, checked)
                }
            }
        }.onFailure { throwable ->
            completeFlight(
                token,
                NPatchRemoteGateway.SyncResult.Failure(
                    throwable.javaClass.simpleName.ifBlank { "Unknown" }
                )
            )
        }
    }

    private fun completeFlight(
        token: NoRootSyncFlightRegistry.Token,
        result: NPatchRemoteGateway.SyncResult
    ) {
        cancelWatchdog(token)
        val completion = syncFlights.takeCompletion(token) ?: return
        runCatching { completion.resultHandler(result) }
        notifyListeners(completion.listeners, result)
    }

    private fun notifyListeners(
        listeners: List<(NPatchRemoteGateway.SyncResult?) -> Unit>,
        result: NPatchRemoteGateway.SyncResult?
    ) {
        listeners.forEach { listener -> runCatching { listener(result) } }
    }

    private fun cancelWatchdog(token: NoRootSyncFlightRegistry.Token) {
        flightWatchdogs.remove(token)?.cancel(false)
    }

    private fun cancelAllWatchdogs() {
        flightWatchdogs.values.forEach { future -> future.cancel(false) }
        flightWatchdogs.clear()
    }

    private fun applyEnabledSyncResult(
        appContext: Context,
        snapshot: NoRootConfigSnapshot,
        activeGeneration: Long,
        attemptedDecision: UserTermsDecision,
        result: NPatchRemoteGateway.SyncResult
    ) {
        if (requestGeneration.get() != activeGeneration ||
            !NoRootSupportStore.isDesiredEnabled(appContext)
        ) return
        val termsSettlement = if (result == NPatchRemoteGateway.SyncResult.Success) {
            settlePublishedTermsDecision(
                appContext = appContext,
                snapshot = snapshot,
                activeGeneration = activeGeneration,
                attemptedDecision = attemptedDecision
            )
        } else {
            null
        }
        val directReady = UserTermsConsentStore.withAuthorityLock {
            PublicationAuthorityStore.current(appContext)?.let {
                it.noRootRevision == snapshot.revision && it.decision.isAuthorized
            } == true
        }
        val remoteRecorded = result != NPatchRemoteGateway.SyncResult.Success ||
            termsSettlement != TermsSettlement.SETTLED || NoRootSupportStore.markRemoteSynced(
                appContext, snapshot.revision, stillCurrent = { requestGeneration.get() == activeGeneration })
        val state = when {
            !remoteRecorded -> NoRootSupportStore.SyncState.ERROR
            directReady && (termsSettlement == null || termsSettlement == TermsSettlement.SETTLED) ->
                successfulSyncState(appContext, snapshot)
            else -> when (result) {
                NPatchRemoteGateway.SyncResult.Success -> {
                    if (termsSettlement != TermsSettlement.SETTLED) {
                        NoRootSupportStore.SyncState.ERROR
                    } else {
                        successfulSyncState(appContext, snapshot)
                    }
                }
                NPatchRemoteGateway.SyncResult.ManagerMissing ->
                    NoRootSupportStore.SyncState.MANAGER_MISSING
                NPatchRemoteGateway.SyncResult.ModuleNotRegistered ->
                    NoRootSupportStore.SyncState.MODULE_NOT_REGISTERED
                NPatchRemoteGateway.SyncResult.ConnectionTimeout ->
                    NoRootSupportStore.SyncState.CONNECTION_TIMEOUT
                is NPatchRemoteGateway.SyncResult.Failure ->
                    NoRootSupportStore.SyncState.ERROR
            }
        }
        val detail = when {
            result is NPatchRemoteGateway.SyncResult.Failure ->
                if (directReady) "manager_cache_${result.errorCode}" else result.errorCode
            termsSettlement != null -> termsSettlement.failureCode
            directReady && result == NPatchRemoteGateway.SyncResult.ManagerMissing -> "manager_cache_unavailable"
            directReady && result == NPatchRemoteGateway.SyncResult.ConnectionTimeout -> "manager_cache_timeout"
            directReady && result == NPatchRemoteGateway.SyncResult.ModuleNotRegistered -> "manager_cache_not_registered"
            else -> null
        }
        NoRootSupportStore.updateSyncState(
            appContext,
            state,
            revision = snapshot.revision,
            detail = detail,
            stillCurrent = { requestGeneration.get() == activeGeneration }
        )
    }

    /**
     * NPatch 写后读回成功后才推进待接受条款；本地提交失败时立即发布原关闭态决定。
     * 这与标准 API 102 发布器保持相同的先远端、后本地、失败回滚顺序。
     */
    private fun settlePublishedTermsDecision(
        appContext: Context,
        snapshot: NoRootConfigSnapshot,
        activeGeneration: Long,
        attemptedDecision: UserTermsDecision
    ): TermsSettlement {
        if (!attemptedDecision.isAuthorized) return TermsSettlement.NOT_AUTHORIZED
        val state = UserTermsConsentStore.readStateOrInitialize(appContext)
        val pending = state.pendingAcceptance ?: run {
            if (!state.decision.isAuthorized) {
                enqueueRemoteSync(
                    context = appContext,
                    snapshot = snapshot,
                    generation = activeGeneration,
                    decision = state.requestedRemoteDecision,
                    resultHandler = {},
                    listener = null
                )
                return TermsSettlement.STALE
            }
            return TermsSettlement.SETTLED
        }
        if (attemptedDecision != UserTermsDecision.ACCEPTED) {
            return TermsSettlement.NOT_AUTHORIZED
        }
        return when (
            UserTermsConsentStore.completePendingAcceptance(appContext, pending.revision)
        ) {
            UserTermsPendingCompletion.COMPLETED -> {
                UserTermsAuthorizationCoordinator.refreshFromExternalPublisher(appContext)
                TermsSettlement.SETTLED
            }
            UserTermsPendingCompletion.STALE -> {
                val latest = UserTermsConsentStore.readStateOrInitialize(appContext)
                enqueueRemoteSync(
                    context = appContext,
                    snapshot = snapshot,
                    generation = activeGeneration,
                    decision = latest.requestedRemoteDecision,
                    resultHandler = {},
                    listener = null
                )
                UserTermsAuthorizationCoordinator.refreshFromExternalPublisher(appContext)
                TermsSettlement.STALE
            }
            UserTermsPendingCompletion.WRITE_FAILED -> {
                enqueueRemoteSync(
                    context = appContext,
                    snapshot = snapshot,
                    generation = activeGeneration,
                    decision = pending.previousDecision,
                    resultHandler = {},
                    listener = null
                )
                UserTermsAuthorizationCoordinator.refreshFromExternalPublisher(appContext)
                TermsSettlement.LOCAL_WRITE_FAILED
            }
        }
    }

    private fun requestedTermsDecision(context: Context): UserTermsDecision =
        UserTermsConsentStore.readStateOrInitialize(context).requestedRemoteDecision

    private fun successfulSyncState(
        appContext: Context,
        snapshot: NoRootConfigSnapshot
    ): NoRootSupportStore.SyncState {
        val status = NoRootSupportStore.readStatus(appContext)
        val targetInfo = runCatching {
            appContext.packageManager.getPackageInfo(NoRootSupportState.TARGET_PACKAGE, 0)
        }.getOrNull()
        val currentTargetVersionCode = targetInfo?.versionCodeCompat ?: 0L
        val heartbeatMatches =
            status.heartbeatRevision == snapshot.revision &&
                status.heartbeatModuleVersion == snapshot.moduleVersionCode &&
                status.heartbeatTargetPackage == NoRootSupportState.TARGET_PACKAGE &&
                currentTargetVersionCode > 0L &&
                status.heartbeatTargetVersion == currentTargetVersionCode &&
                status.heartbeatTargetUpdateTime == (targetInfo?.lastUpdateTime ?: 0L)
        return if (heartbeatMatches) NoRootSupportStore.SyncState.ACTIVE
        else NoRootSupportStore.SyncState.RESTART_REQUIRED
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.compat.CompatibilityReceiptPublisher
import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import com.Bilibili_Innocent_Lab.xposedmodule.BuildConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.MineComponentSnapshotCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnostics
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnosticsCodec
import io.github.jichuo1.meguviz.android.extensions.versionCodeCompat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Provider 主动发布与反向 Binder 查询；所有 IPC 都在独立有界线程，不占用扫描/持久化线程。 */
internal object HostReceiptHost {
    private const val RESUME_COOLDOWN_MS = 30_000L
    private const val PROVIDER_FALLBACK_DELAY_MS = 1_500L

    private data class EnvelopePayload(val payload: String, val source: HostRuntimeDiagnosticsSource)

    private class Publication(
        val payload: String,
        val source: HostRuntimeDiagnosticsSource,
        val packet: SharedReceiptPacket<Bundle>
    )

    private class RefreshPass(
        val register: Publication,
        val snapshots: Map<String, Publication>
    )

    private val started = SystemClock.elapsedRealtime().coerceAtLeast(1L)
    private val receiptSequence = ReceiptEnvelopeSequencer()
    private val initialized = AtomicBoolean(false)
    private val refreshThrottle = RefreshThrottle()
    private val diagnosticsScheduled = AtomicBoolean(false)
    private val latest = ConcurrentHashMap<String, Publication>()
    private val worker = HostReceiptWire.executor("bil-receipt-publish")
    private val prepareBound = HostReceiptWire.executor("bil-bound-prepare")
    private val boundDirty = ConcurrentHashMap<String, Publication>()
    private val boundPreparing = AtomicBoolean(false)
    private val queries = HostReceiptWire.executor("bil-receipt-response")
    private val fallbackHandler by lazy { Handler(Looper.getMainLooper()) }
    private val publications = LatestValuePublisher<String, Publication>(
        { worker.execute(it) }, { channel, value -> send(channel, value) })
    @Volatile private var context: Context? = null
    @Volatile private var moduleUid = -1
    @Volatile private var source: HostRuntimeDiagnosticsSource? = null
    @Volatile private var pluginOnlyMode = false
    @Volatile private var hostProcessName: String = PluginRuntimeDiagnosticsCodec.TARGET_PACKAGE

    fun setModuleUid(uid: Int) {
        if (uid >= android.os.Process.FIRST_APPLICATION_UID && uid != android.os.Process.myUid()) {
            moduleUid = uid
        }
    }

    private val endpoint = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != HostReceiptWire.QUERY) return super.onTransact(code, data, reply, flags)
            if (moduleUid < 0 || getCallingUid() != moduleUid || data.dataSize() > 4096) return false
            return runCatching {
                data.enforceInterface(HostReceiptWire.DESCRIPTOR)
                val channel = data.readString().orEmpty()
                val nonce = data.readString().orEmpty()
                val response = data.readStrongBinder() ?: return@runCatching false
                val nonCore = channel != HostReceiptWire.DIAGNOSTICS && channel !in MineComponentSnapshotCodec.ALLOWED_SURFACES
                if (nonCore && channel != HostReceiptWire.PLUGIN_DIAGNOSTICS)
                    return@runCatching false
                if (!HostRuntimeDiagnosticsQueryContract.isValidNonce(nonce)) return@runCatching false
                queries.execute {
                    HostThreadGuard.run("receipt.response") {
                        val value = when (channel) {
                            HostReceiptWire.DIAGNOSTICS -> HostRuntimeDiagnosticsBridge.response(nonce)
                            HostReceiptWire.PLUGIN_DIAGNOSTICS -> PluginRuntimeDiagnostics.response(nonce)
                            else -> MineComponentSnapshotHostBridge.response(channel, nonce)
                        }
                        if (value == null) return@run
                        val outgoing = Parcel.obtain()
                        try {
                            outgoing.writeInterfaceToken(HostReceiptWire.DESCRIPTOR)
                            outgoing.writeString(nonce)
                            outgoing.writeBundle(value)
                            if (outgoing.dataSize() > HostReceiptWire.MAX_ONEWAY_PARCEL_BYTES) {
                                ReceiptQueryLog.failure("oneway_response", ReceiptQueryFailure.MALFORMED_RESPONSE)
                                return@run
                            }
                            response.transact(HostReceiptWire.RESPONSE, outgoing, null, IBinder.FLAG_ONEWAY)
                        } finally { outgoing.recycle() }
                    }
                }
                true
            }.getOrDefault(false)
        }
    }

    fun initialize(application: Context, processSource: HostRuntimeDiagnosticsSource) {
        context = application.applicationContext ?: application
        source = processSource
        pluginOnlyMode = false
        hostProcessName = PluginRuntimeDiagnosticsCodec.TARGET_PACKAGE
        PluginRuntimeDiagnostics.updateHostProcess(PluginRuntimeDiagnosticsCodec.TARGET_PACKAGE)
        PluginRuntimeDiagnostics.updateHostSource(processSource)
        // attach.before 的 applicationContext 可能尚未建立，不能提前消耗监听的一次性标记。
        val app = context as? Application
        if (app != null && initialized.compareAndSet(false, true)) {
            app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(activity: Activity) { refresh(force = false) }
                override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            })
        }
        refresh(force = true)
    }

    /**
     * 非主进程（如 `:ijkservice`）轻量插件诊断通道初始化：
     * 仅允许发布 `PLUGIN_DIAGNOSTICS`，不注册主进程 Activity 监听、不触发 `REGISTER`/`DIAGNOSTICS`，
     * 避免覆盖模块侧主进程会话或抢占 Agent 通道。
     */
    fun initializePluginOnly(
        application: Context,
        processSource: HostRuntimeDiagnosticsSource,
        processName: String = PluginRuntimeDiagnosticsCodec.MEDIA_PROCESS_NAME
    ) {
        if (processName !in PluginRuntimeDiagnosticsCodec.ALLOWED_PROCESS_NAMES ||
            processName == PluginRuntimeDiagnosticsCodec.TARGET_PACKAGE ||
            !processSource.isComplete
        ) {
            return
        }
        context = application.applicationContext ?: application
        source = processSource
        hostProcessName = processName
        pluginOnlyMode = true
        PluginRuntimeDiagnostics.updateHostProcess(processName)
        PluginRuntimeDiagnostics.updateHostSource(processSource)
    }

    @Suppress("DEPRECATION")
    fun initializePluginOnly(
        application: Context,
        processName: String
    ): Boolean {
        if (processName !in PluginRuntimeDiagnosticsCodec.ALLOWED_PROCESS_NAMES ||
            processName == PluginRuntimeDiagnosticsCodec.TARGET_PACKAGE
        ) {
            return false
        }
        val app = application.applicationContext ?: application
        val currentSource = runCatching {
            val info = app.packageManager.getPackageInfo(HostRuntimeDiagnosticsQueryContract.TARGET_PACKAGE, 0)
            HostRuntimeDiagnosticsSource(
                targetVersionCode = info.versionCodeCompat,
                targetUpdateTime = info.lastUpdateTime,
                moduleVersionCode = BuildConfig.VERSION_CODE.toLong()
            ).takeIf { it.isComplete }
        }.getOrNull() ?: return false
        initializePluginOnly(app, currentSource, processName)
        return true
    }

    fun publish(channel: String, payload: String, processSource: HostRuntimeDiagnosticsSource) {
        val nonCore = channel != HostReceiptWire.DIAGNOSTICS && channel !in MineComponentSnapshotCodec.ALLOWED_SURFACES
        if (nonCore && channel != HostReceiptWire.PLUGIN_DIAGNOSTICS) return
        if (pluginOnlyMode && channel != HostReceiptWire.PLUGIN_DIAGNOSTICS) return
        if (channel == HostReceiptWire.PLUGIN_DIAGNOSTICS &&
            (payload.length > PluginRuntimeDiagnosticsCodec.MAX_PAYLOAD_CHARS ||
                payload.toByteArray(Charsets.UTF_8).size + 4096 > HostReceiptWire.MAX_PARCEL_BYTES)
        ) return
        val encoded = HostReceiptWire.encodePayload(payload)
        if (!HostReceiptWire.withinOnewayBudget(encoded)) {
            ReceiptQueryLog.failure("publish_budget", ReceiptQueryFailure.MALFORMED_RESPONSE)
            return
        }
        if (channel == HostReceiptWire.PLUGIN_DIAGNOSTICS) {
            PluginRuntimeDiagnostics.updateHostSource(processSource)
        }
        val value = createPublication(channel, payload, processSource)
        latest[channel] = value
        if (!publications.submit(channel, value)) {
            scheduleBound(channel, value)
            refreshThrottle.markDirty()
            ReceiptQueryLog.failure("publish_queue", ReceiptQueryFailure.SEND_FAILED)
        }
    }

    fun publishPluginDiagnostics() {
        if (PluginRuntimeDiagnostics.isEmpty()) return
        val currentSource = source ?: return
        val payload = runCatching { PluginRuntimeDiagnostics.encodeSnapshot() }.getOrNull() ?: return
        publish(HostReceiptWire.PLUGIN_DIAGNOSTICS, payload, currentSource)
    }

    /** 安装链完成时立即发首份诊断，不等待磁盘的 30 秒合并窗口。 */
    fun diagnosticsReady() {
        if (pluginOnlyMode) return
        val currentSource = source ?: return
        val value = createPublication(HostReceiptWire.DIAGNOSTICS, "", currentSource)
        if (!diagnosticsScheduled.compareAndSet(false, true)) return
        runCatching { worker.execute {
            try {
                HostThreadGuard.run("receipt.ready") {
                    if (!send(HostReceiptWire.DIAGNOSTICS, value)) send(HostReceiptWire.DIAGNOSTICS, value)
                }
            } finally { diagnosticsScheduled.set(false) }
        } }.onFailure {
            diagnosticsScheduled.set(false)
            scheduleBound(HostReceiptWire.DIAGNOSTICS, value)
        }
    }

    /** 模块进程被回收后，在宿主下次前台事件重建会话；带脏标记与最小冷却节流，无轮询、无常驻服务。 */
    private fun refresh(force: Boolean = false) {
        if (pluginOnlyMode) return
        val initialSource = source ?: return
        if (!refreshThrottle.tryAcquire(force)) return
        val initialPass = prepareRefreshPass(source ?: initialSource)
        runCatching { worker.execute {
            var pendingPass: RefreshPass? = initialPass
            while (pendingPass != null) {
                val pass = pendingPass
                var succeeded = false
                try {
                    HostThreadGuard.run("receipt.refresh") {
                        succeeded = executeRefreshPass(pass)
                    }
                } finally {
                    pendingPass = if (refreshThrottle.complete(succeeded)) {
                        val activeSource = source
                        if (activeSource != null) {
                            prepareRefreshPass(activeSource)
                        } else {
                            refreshThrottle.cancelLaunch()
                            null
                        }
                    } else {
                        null
                    }
                }
            }
        } }.onFailure {
            refreshThrottle.cancelLaunch()
            scheduleBound(HostReceiptWire.REGISTER, initialPass.register)
            initialPass.snapshots.forEach(::scheduleBound)
        }
    }

    private fun prepareRefreshPass(currentSource: HostRuntimeDiagnosticsSource): RefreshPass {
        val registerPub = createPublication(HostReceiptWire.REGISTER, "", currentSource)
        val diagPub = createPublication(HostReceiptWire.DIAGNOSTICS, "", currentSource)
        latest[HostReceiptWire.DIAGNOSTICS] = diagPub
        val snapshots = linkedMapOf<String, Publication>().apply {
            putAll(latest)
            this[HostReceiptWire.DIAGNOSTICS] = diagPub
        }
        return RefreshPass(registerPub, snapshots)
    }

    private fun executeRefreshPass(pass: RefreshPass): Boolean {
        if (!send(HostReceiptWire.REGISTER, pass.register)) return false
        var allAccepted = true
        pass.snapshots.forEach { (channel, snapshot) ->
            val current = latest[channel] ?: snapshot
            if (!send(channel, current)) allAccepted = false
        }
        return allAccepted
    }

    private fun createPublication(
        channel: String,
        payload: String,
        processSource: HostRuntimeDiagnosticsSource
    ): Publication = Publication(
        payload = payload,
        source = processSource,
        packet = SharedReceiptPacket(
            builder = { envelope(channel, EnvelopePayload(payload, processSource)) },
            copier = ::Bundle
        )
    )

    private fun envelope(channel: String, value: EnvelopePayload): Bundle? = runCatching {
        val app = context ?: return@runCatching null
        // PackageManager 可能发生 IPC，必须位于本地排序点之外；受 HMA/包可见性限制失败时只保留 moduleUid = -1。
        if (moduleUid < 0) {
            val resolvedUid = runCatching {
                app.packageManager.getApplicationInfo(BuildConfig.APPLICATION_ID, 0).uid
            }.getOrNull()
            if (resolvedUid != null) setModuleUid(resolvedUid)
        }
        val stamped = receiptSequence.capture {
            // 快照与编号一同固定，旧载荷不能在另一通道发送新值后领取较大的编号。
            when (channel) {
                HostReceiptWire.DIAGNOSTICS ->
                    value.copy(payload = HostRuntimeDiagnosticsCodec.encode(HostRuntimeDiagnosticsBridge.snapshot()))
                HostReceiptWire.PLUGIN_DIAGNOSTICS ->
                    value.copy(payload = value.payload.ifEmpty { PluginRuntimeDiagnostics.encodeSnapshot() })
                HostReceiptWire.REGISTER -> value
                else -> latest[channel]?.let { EnvelopePayload(it.payload, it.source) } ?: value
            }
        }
        val outgoing = stamped.value
        if (channel == HostReceiptWire.PLUGIN_DIAGNOSTICS &&
            outgoing.payload.length > PluginRuntimeDiagnosticsCodec.MAX_PAYLOAD_CHARS
        ) {
            return@runCatching null
        }
        val bundle = Bundle().apply {
            putInt("version", HostReceiptWire.VERSION)
            putLong("started", started)
            putLong("sequence", stamped.sequence)
            putBinder("endpoint", endpoint)
            if (pluginOnlyMode) {
                putBoolean("plugin_only", true)
                putString("process_name", hostProcessName)
            } else {
                com.Bilibili_Innocent_Lab.xposedmodule.agent.host.HostAgentRuntime.endpoint()?.let {
                    putBinder(com.Bilibili_Innocent_Lab.xposedmodule.agent.AgentWire.ENDPOINT_KEY, it)
                }
            }
            putString("channel", channel)
            putString("digest", HostRuntimeDiagnosticsQueryContract.sha256(outgoing.payload))
            putLong("target_version", outgoing.source.targetVersionCode)
            putLong("target_update", outgoing.source.targetUpdateTime)
            putLong("module_version", outgoing.source.moduleVersionCode)
        }
        val encoded = HostReceiptWire.writePayloadToBundle(bundle, outgoing.payload)
        if (!HostReceiptWire.withinOnewayBudget(encoded)) {
            return@runCatching null
        }
        val parcelBytes = HostReceiptWire.measureParcelBytes(bundle)
        if (parcelBytes > HostReceiptWire.MAX_ONEWAY_PARCEL_BYTES ||
            parcelBytes > HostReceiptWire.MAX_PARCEL_BYTES
        ) {
            return@runCatching null
        }
        bundle
    }.getOrNull()

    private fun scheduleBound(channel: String, value: Publication) {
        if (value.packet.isPrimaryDelivered()) return
        boundDirty[channel] = value
        drainBound()
    }

    private fun drainBound() {
        if (!boundPreparing.compareAndSet(false, true)) return
        runCatching { prepareBound.execute {
            try {
                while (true) {
                    val entry = boundDirty.entries.firstOrNull() ?: break
                    if (!boundDirty.remove(entry.key, entry.value)) continue
                    if (entry.value.packet.isPrimaryDelivered()) continue
                    val app = context ?: continue
                    entry.value.packet.getOrBuild()?.let { CompatibilityReceiptPublisher.publish(app, it) }
                }
            } finally {
                boundPreparing.set(false)
                if (boundDirty.isNotEmpty()) drainBound()
            }
        } }.onFailure { boundPreparing.set(false) }
    }

    @Suppress("DEPRECATION")
    private fun send(channel: String, value: Publication): Boolean {
        val app = context ?: return false
        val extras = value.packet.getOrBuild() ?: return false
        val parcelBytes = HostReceiptWire.measureParcelBytes(extras)
        if (parcelBytes > HostReceiptWire.MAX_ONEWAY_PARCEL_BYTES ||
            parcelBytes > HostReceiptWire.MAX_PARCEL_BYTES
        ) {
            ReceiptQueryLog.failure("provider_budget", ReceiptQueryFailure.MALFORMED_RESPONSE)
            return false
        }
        val delayedFallback = HostThreadGuard.runnable("receipt.bound_fallback") {
            if (!value.packet.isPrimaryDelivered()) {
                scheduleBound(channel, value)
            }
        }
        val fallbackScheduled = runCatching {
            fallbackHandler.postDelayed(delayedFallback, PROVIDER_FALLBACK_DELAY_MS)
        }.getOrDefault(false)
        val accepted = runCatching {
            app.contentResolver.acquireUnstableContentProviderClient("${BuildConfig.APPLICATION_ID}.roaming")?.use {
                it.call(HostReceiptWire.METHOD, null, extras)?.getBoolean("accepted") == true
            } == true
        }.getOrDefault(false)
        if (fallbackScheduled) {
            runCatching { fallbackHandler.removeCallbacks(delayedFallback) }
        }
        if (accepted) {
            value.packet.markPrimaryDelivered()
            CompatibilityReceiptPublisher.acknowledge(channel, extras.getLong("sequence"))
        } else {
            // 仅在主 Provider 通道失败（或延迟兜底）时触发 CompatibilityReceiptPublisher，避免正常冷启动重复 bindService。
            scheduleBound(channel, value)
            refreshThrottle.markDirty()
            ReceiptQueryLog.failure("provider", ReceiptQueryFailure.SEND_FAILED)
        }
        return accepted
    }
}

/** 宿主前台切屏刷新节流：带脏标记、并发在途合并与最小冷却窗口，避免频繁转场重复建包/IPC。 */
internal class RefreshThrottle(
    private val cooldownMs: Long = 30_000L,
    private val clock: () -> Long = SystemClock::elapsedRealtime
) {
    private var hasAttempted = false
    private var lastAttemptAtMs = 0L
    private var dirty = false
    private var pendingForce = false
    private var inFlight = false

    @Synchronized
    fun markDirty() {
        dirty = true
    }

    @Synchronized
    fun tryAcquire(force: Boolean): Boolean {
        dirty = true
        if (force) pendingForce = true
        if (inFlight) return false
        val now = clock()
        if (!pendingForce && hasAttempted && (now - lastAttemptAtMs) < cooldownMs) {
            return false
        }
        dirty = false
        pendingForce = false
        inFlight = true
        hasAttempted = true
        lastAttemptAtMs = now
        return true
    }

    @Synchronized
    fun flushPendingIfReady(): Boolean {
        if (inFlight || (!dirty && !pendingForce)) return false
        val now = clock()
        if (!pendingForce && hasAttempted && (now - lastAttemptAtMs) < cooldownMs) {
            return false
        }
        dirty = false
        pendingForce = false
        inFlight = true
        hasAttempted = true
        lastAttemptAtMs = now
        return true
    }

    @Synchronized
    fun complete(succeeded: Boolean = true): Boolean {
        inFlight = false
        if (!succeeded) dirty = true
        if (!dirty && !pendingForce) return false
        val now = clock()
        if (!pendingForce && hasAttempted && (now - lastAttemptAtMs) < cooldownMs) {
            return false
        }
        dirty = false
        pendingForce = false
        inFlight = true
        hasAttempted = true
        lastAttemptAtMs = now
        return true
    }

    @Synchronized
    fun cancelLaunch() {
        inFlight = false
        dirty = true
    }

    @Synchronized
    fun isDirty(): Boolean = dirty
}

/** 双通道同次发送共享单次序列化与编号结果，并为独立消费者提供隔离副本。 */
internal class SharedReceiptPacket<T : Any>(
    private val builder: () -> T?,
    private val copier: (T) -> T = { it }
) {
    private val lock = Any()
    @Volatile private var cached: T? = null
    @Volatile private var completedOnPrimary = false

    fun getOrBuild(): T? {
        cached?.let { return copier(it) }
        synchronized(lock) {
            cached?.let { return copier(it) }
            val built = builder() ?: return null
            cached = built
            return copier(built)
        }
    }

    fun markPrimaryDelivered() {
        completedOnPrimary = true
    }

    fun isPrimaryDelivered(): Boolean = completedOnPrimary
}

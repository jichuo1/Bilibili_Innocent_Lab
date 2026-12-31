// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ReflectAccess
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.ui.overlay.ReplyTopologyPanelStrings
import com.bilab.plugin.api.spi.PluginCommentProbeCancellation
import com.bilab.plugin.api.spi.PluginCommentProbeFailure
import com.bilab.plugin.api.spi.PluginCommentProbeMode
import com.bilab.plugin.api.spi.PluginCommentProbeResult
import com.bilab.plugin.api.spi.PluginCommentProbeTarget
import com.bilab.plugin.api.spi.PluginCommentThreadHealth
import com.bilab.plugin.api.spi.PluginCommentVisibilityVerdict
import io.github.jichuo1.meguviz.android.extensions.toast
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Metadata-only receipt captured from a host comment submission (`POST /x/v2/reply/add`,
 * Java `ReplyMoss.addReply`, or KMP `KReplyMoss.addReply`). Never retains comment body text,
 * author names, UIDs or authentication tokens.
 */
internal data class CommentSendReceiptEvent(
    val replyType: Long,
    val oid: Long,
    val rootRpid: Long,
    val targetRpid: Long,
    val parentRpid: Long = 0L,
    val dialogId: Long = 0L,
    val platformCode: Int = 0,
    val accepted: Boolean = true,
    val platformMarkedInvisible: Boolean? = null,
    val channel: String = ""
)

/**
 * Post-send automatic visibility verification & delayed recheck ("秋后算账" detection) coordinator.
 *
 * Lifecycle & performance invariants:
 * - Zero work on Hook callbacks when the comment-visibility plugin is inactive.
 * - Cross-family deduplication prevents duplicate probes when both OkHttp and Moss observe one send.
 * - Only holds `WeakReference<Activity>`; zero strong View/Activity/host-object retention.
 * - Bounded in-flight probes and dedicated daemon `ScheduledExecutorService`; never blocks main thread.
 */
internal object CommentVisibilityAutoProbeCoordinator {

    const val OFFICIAL_APPEAL_URL = "https://www.bilibili.com/h5/comment/appeal"
    private const val INITIAL_SETTLE_DELAY_MS = 2_500L
    private const val DEDUP_WINDOW_MS = 8_000L
    private const val MAX_DEDUP_KEYS = 32
    private const val MAX_TRACKED_TASKS = 8

    private val mainHandler: Handler by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        Handler(Looper.getMainLooper())
    }
    private val lifecycleInstalled = AtomicBoolean(false)
    private val resumedActivityRef = AtomicReference<WeakReference<Activity>?>(null)
    private val applicationRef = AtomicReference<WeakReference<Application>?>(null)

    private val lock = Any()
    private var scheduler: ScheduledExecutorService? = null
    private val recentSendTimestamps = object : LinkedHashMap<String, Long>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
            size > MAX_DEDUP_KEYS
    }
    private val activeTasks = object : LinkedHashMap<Long, TrackedAutoProbe>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, TrackedAutoProbe>?): Boolean {
            if (size > MAX_TRACKED_TASKS) {
                eldest?.value?.cancel()
                return true
            }
            return false
        }
    }

    fun attachApplication(application: Application?) {
        val app = application ?: return
        applicationRef.set(WeakReference(app))
        if (!lifecycleInstalled.compareAndSet(false, true)) return
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                resumedActivityRef.set(WeakReference(activity))
            }

            override fun onActivityPaused(activity: Activity) {
                val current = resumedActivityRef.get()?.get()
                if (current === activity) {
                    resumedActivityRef.set(null)
                }
            }

            override fun onActivityDestroyed(activity: Activity) {
                val current = resumedActivityRef.get()?.get()
                if (current === activity) {
                    resumedActivityRef.set(null)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        }
        try {
            app.registerActivityLifecycleCallbacks(callbacks)
        } catch (_: Throwable) {
            lifecycleInstalled.set(false)
        }
    }

    fun cancelAllPending() {
        val toCancel = synchronized(lock) {
            val snapshot = ArrayList(activeTasks.values)
            activeTasks.clear()
            recentSendTimestamps.clear()
            snapshot
        }
        for (task in toCancel) {
            task.cancel()
        }
    }

    fun onSendObserved(event: CommentSendReceiptEvent) {
        if (event.accepted && event.targetRpid > 0L) {
            CommentVisibilitySelfAuthorResolver.recordSelfSentRpid(event.targetRpid)
        }
        val provider = CommentVisibilityProviderBridge.activeProvider()
        val deferredBootstrap = provider == null && CommentVisibilityProviderBridge.isBootstrapUnavailable()
        if (provider == null && !deferredBootstrap) return
        if (event.replyType <= 0L || event.oid <= 0L) return
        if (event.accepted && event.targetRpid <= 0L) return
        if (provider != null && !provider.isAutoCheckOnSendEnabled()) return
        if (deferredBootstrap) {
            CommentVisibilityProviderBridge.requestDeferredReprobe()
        }

        val nowMs = SystemClock.elapsedRealtime()
        val dedupKey = if (event.accepted) {
            "ok:${event.replyType}:${event.oid}:${event.targetRpid}"
        } else {
            "rej:${event.replyType}:${event.oid}:${event.rootRpid}:${event.platformCode}"
        }
        synchronized(lock) {
            val prev = recentSendTimestamps[dedupKey]
            if (prev != null && (nowMs - prev) in 0L..DEDUP_WINDOW_MS) {
                return
            }
            recentSendTimestamps[dedupKey] = nowMs
        }

        val effectiveRoot = if (event.rootRpid > 0L) event.rootRpid else event.targetRpid
        val worker = ensureScheduler()

        if (!event.accepted) {
            // Platform immediately rejected comment send: record receipt in history and notify user without extra HTTP.
            val syntheticTargetRpid = event.targetRpid.takeIf { it > 0L } ?: effectiveRoot.takeIf { it > 0L } ?: 1L
            val syntheticRoot = effectiveRoot.takeIf { it > 0L } ?: syntheticTargetRpid
            val target = PluginCommentProbeTarget(
                replyType = event.replyType,
                oid = event.oid,
                rootRpid = syntheticRoot,
                targetRpid = syntheticTargetRpid,
                seenInCurrentView = false,
                forceRefresh = true,
                dialogId = event.dialogId,
                parentRpid = event.parentRpid,
                sendReceiptCode = event.platformCode,
                sendAccepted = false,
                probeMode = PluginCommentProbeMode.POST_SEND_INITIAL
            )
            val cancellation = SimpleCancellation()
            val runRejected = Runnable {
                HostThreadGuard.run("comment_visibility.auto_rejected") {
                    val active = CommentVisibilityProviderBridge.activeProvider() ?: return@run
                    if (!active.isAutoCheckOnSendEnabled()) return@run
                    val result = active.probe(target, cancellation)
                    notifyUser(result, isRecheck = false)
                }
            }
            try {
                if (deferredBootstrap) {
                    worker.schedule(runRejected, 400L, TimeUnit.MILLISECONDS)
                } else {
                    worker.execute(runRejected)
                }
            } catch (_: Throwable) {
            }
            return
        }

        val tracked = TrackedAutoProbe()
        synchronized(lock) {
            activeTasks.remove(event.targetRpid)?.cancel()
            activeTasks[event.targetRpid] = tracked
        }

        val initialTarget = PluginCommentProbeTarget(
            replyType = event.replyType,
            oid = event.oid,
            rootRpid = effectiveRoot,
            targetRpid = event.targetRpid,
            seenInCurrentView = true,
            forceRefresh = true,
            dialogId = event.dialogId,
            parentRpid = event.parentRpid,
            platformMarkedInvisible = event.platformMarkedInvisible,
            sendReceiptCode = event.platformCode,
            sendAccepted = true,
            probeMode = PluginCommentProbeMode.POST_SEND_INITIAL
        )

        try {
            val initialFuture = worker.schedule(
                {
                    HostThreadGuard.run("comment_visibility.auto_initial") {
                        var recheckScheduled = false
                        try {
                            if (tracked.cancellation.isCancelled) return@run
                            val active = CommentVisibilityProviderBridge.activeProvider() ?: return@run
                            if (!active.isAutoCheckOnSendEnabled()) return@run
                            val initialResult = active.probe(initialTarget, tracked.cancellation)
                            if (tracked.cancellation.isCancelled ||
                                initialResult.failure == PluginCommentProbeFailure.CANCELLED
                            ) {
                                return@run
                            }
                            notifyUser(initialResult, isRecheck = false)

                            val recheckDelayMs = active.delayedRecheckDelayMillis()
                            if (recheckDelayMs > 0L && shouldScheduleRecheck(initialResult)) {
                                val recheckTarget = initialTarget.copy(
                                    platformMarkedInvisible = null,
                                    sendReceiptCode = null,
                                    sendAccepted = null,
                                    forceRefresh = true,
                                    probeMode = PluginCommentProbeMode.POST_SEND_RECHECK
                                )
                                val recheckFuture = worker.schedule(
                                    {
                                        HostThreadGuard.run("comment_visibility.auto_recheck") {
                                            try {
                                                if (tracked.cancellation.isCancelled) return@run
                                                val currentProvider =
                                                    CommentVisibilityProviderBridge.activeProvider() ?: return@run
                                                if (!currentProvider.isAutoCheckOnSendEnabled()) return@run
                                                val recheckResult =
                                                    currentProvider.probe(recheckTarget, tracked.cancellation)
                                                if (tracked.cancellation.isCancelled ||
                                                    recheckResult.failure == PluginCommentProbeFailure.CANCELLED
                                                ) {
                                                    return@run
                                                }
                                                notifyUser(recheckResult, isRecheck = true)
                                            } finally {
                                                removeTracked(event.targetRpid, tracked)
                                            }
                                        }
                                    },
                                    recheckDelayMs,
                                    TimeUnit.MILLISECONDS
                                )
                                tracked.setFuture(recheckFuture)
                                recheckScheduled = true
                            }
                        } finally {
                            if (!recheckScheduled) {
                                removeTracked(event.targetRpid, tracked)
                            }
                        }
                    }
                },
                INITIAL_SETTLE_DELAY_MS,
                TimeUnit.MILLISECONDS
            )
            tracked.setFuture(initialFuture)
        } catch (_: Throwable) {
            removeTracked(event.targetRpid, tracked)
            tracked.cancel()
        }
    }

    private fun removeTracked(targetRpid: Long, tracked: TrackedAutoProbe) {
        synchronized(lock) {
            if (activeTasks[targetRpid] === tracked) {
                activeTasks.remove(targetRpid)
            }
        }
    }

    fun openOfficialAppealPage(activity: Activity): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(OFFICIAL_APPEAL_URL)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    internal fun shouldScheduleRecheck(result: PluginCommentProbeResult): Boolean =
        when (result.verdict) {
            PluginCommentVisibilityVerdict.PUBLIC_VISIBLE,
            PluginCommentVisibilityVerdict.NOT_SEEN_IN_COMPLETE_SCAN,
            PluginCommentVisibilityVerdict.INSUFFICIENT_EVIDENCE -> true
            else -> false
        }

    internal fun formatAutoProbeNotice(
        strings: ReplyTopologyPanelStrings,
        result: PluginCommentProbeResult,
        isRecheck: Boolean
    ): String? {
        if (result.failure == PluginCommentProbeFailure.CANCELLED) return null
        if (isRecheck) {
            val prev = result.previousVerdict
            return when {
                prev == PluginCommentVisibilityVerdict.PUBLIC_VISIBLE &&
                    (result.verdict == PluginCommentVisibilityVerdict.NOT_SEEN_IN_COMPLETE_SCAN ||
                        result.verdict == PluginCommentVisibilityVerdict.PLATFORM_SELF_ONLY ||
                        result.verdict == PluginCommentVisibilityVerdict.PLATFORM_REMOVED) ->
                    strings.probeAutoRecheckDegraded
                prev != null &&
                    prev != PluginCommentVisibilityVerdict.PUBLIC_VISIBLE &&
                    result.verdict == PluginCommentVisibilityVerdict.PUBLIC_VISIBLE ->
                    strings.probeAutoRecheckRecovered
                else -> null
            }
        }
        val core = ReplyTopologyCoordinator.formatVisibilityProbeMessage(strings, result)
        return "${strings.probeAutoPrefix}$core"
    }

    internal fun formatThreadHealthSuffix(
        strings: ReplyTopologyPanelStrings,
        health: PluginCommentThreadHealth
    ): String = when (health) {
        PluginCommentThreadHealth.SELECTION_ONLY -> strings.probeThreadSelectionSuffix
        PluginCommentThreadHealth.INPUT_DISABLED -> strings.probeThreadClosedSuffix
        else -> ""
    }

    internal fun resolveToastContext(): Context? =
        resumedActivityRef.get()?.get()
            ?.takeIf { !it.isFinishing && !it.isDestroyed }
            ?: applicationRef.get()?.get()
            ?: runCatching { ReflectAccess.currentApplication() }.getOrNull()

    private fun notifyUser(result: PluginCommentProbeResult, isRecheck: Boolean) {
        mainHandler.post {
            HostThreadGuard.run("comment_visibility.auto_toast") {
                val context = resolveToastContext() ?: return@run
                val strings = ReplyTopologyPanelStrings.resolve(context)
                val notice = formatAutoProbeNotice(strings, result, isRecheck) ?: return@run
                context.toast(notice)
            }
        }
    }

    private fun ensureScheduler(): ScheduledExecutorService = synchronized(lock) {
        val existing = scheduler
        if (existing != null && !existing.isShutdown) {
            existing
        } else {
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "BIL-CommentVisAuto").apply { isDaemon = true }
            }.also { scheduler = it }
        }
    }

    private class TrackedAutoProbe {
        val cancellation = SimpleCancellation()
        private val futureRef = AtomicReference<ScheduledFuture<*>?>(null)

        fun setFuture(future: ScheduledFuture<*>) {
            futureRef.set(future)
            if (cancellation.isCancelled) {
                future.cancel(false)
            }
        }

        fun cancel() {
            cancellation.cancel()
            futureRef.getAndSet(null)?.cancel(false)
        }
    }

    private class SimpleCancellation : PluginCommentProbeCancellation {
        @Volatile
        private var cancelled = false
        private val actions = ArrayList<() -> Unit>(2)

        override val isCancelled: Boolean get() = cancelled

        override fun onCancel(action: () -> Unit) {
            val runNow = synchronized(this) {
                if (cancelled) true else {
                    actions += action
                    false
                }
            }
            if (runNow) {
                try {
                    action()
                } catch (_: Throwable) {
                }
            }
        }

        fun cancel() {
            val snapshot = synchronized(this) {
                if (cancelled) return
                cancelled = true
                ArrayList(actions).also { actions.clear() }
            }
            snapshot.forEach { action ->
                try {
                    action()
                } catch (_: Throwable) {
                }
            }
        }
    }
}

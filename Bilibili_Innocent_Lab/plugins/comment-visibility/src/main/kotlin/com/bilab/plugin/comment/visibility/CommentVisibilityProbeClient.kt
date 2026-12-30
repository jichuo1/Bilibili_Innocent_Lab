// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.comment.visibility

import com.bilab.plugin.api.spi.PluginCommentProbeCancellation
import com.bilab.plugin.api.spi.PluginCommentProbeFailure
import com.bilab.plugin.api.spi.PluginCommentProbeHistoryEntry
import com.bilab.plugin.api.spi.PluginCommentProbeMode
import com.bilab.plugin.api.spi.PluginCommentProbeResult
import com.bilab.plugin.api.spi.PluginCommentProbeTarget
import com.bilab.plugin.api.spi.PluginCommentThreadHealth
import com.bilab.plugin.api.spi.PluginCommentVisibilityClient
import com.bilab.plugin.api.spi.PluginCommentVisibilityVerdict
import com.bilab.plugin.comment.visibility.evidence.CommentEvidenceEvent
import com.bilab.plugin.comment.visibility.evidence.CommentEvidenceReducer
import com.bilab.plugin.comment.visibility.evidence.CommentEvidenceState
import com.bilab.plugin.comment.visibility.evidence.DiscussionIdentity
import com.bilab.plugin.comment.visibility.evidence.EvidenceAssessment
import com.bilab.plugin.comment.visibility.evidence.EvidenceFreshness
import com.bilab.plugin.comment.visibility.evidence.ExplicitPlatformState
import com.bilab.plugin.comment.visibility.evidence.LocalFilterStatus
import com.bilab.plugin.comment.visibility.evidence.MonotonicClock
import com.bilab.plugin.comment.visibility.evidence.ObservationFailureKind
import com.bilab.plugin.comment.visibility.evidence.ObservationPerspective
import com.bilab.plugin.comment.visibility.evidence.SendReceiptStatus
import com.bilab.plugin.comment.visibility.evidence.SubjectKind
import java.net.HttpURLConnection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Coordinates Bilibili's multi-endpoint anonymous public lookup (`reply/main?seek_rpid`, `reply/reply`,
 * `reply/dialog/cursor`, `reply/jump`) with the pure-Kotlin [CommentEvidenceReducer] kernel, a bounded
 * metadata-only LRU cache, and a bounded in-memory history for delayed-recheck regression detection.
 */
internal class CommentVisibilityProbeClient(
    moduleVersion: String,
    settings: Map<String, String>,
    private val config: CommentVisibilityConfig = CommentVisibilityConfig.fromSettings(settings),
    private val clock: MonotonicClock = defaultMonotonicClock(),
    private val fingerprint: BilibiliAnonymousFingerprint = BilibiliAnonymousFingerprint(
        enabled = config.anonymousFingerprintEnabled,
        clock = clock
    ),
    private val probe: BilibiliPublicReplyProbe = BilibiliPublicReplyProbe(
        moduleVersion = moduleVersion,
        fingerprint = fingerprint
    ),
    private val wallClockMillis: () -> Long = System::currentTimeMillis
) : PluginCommentVisibilityClient {

    private val reducer = CommentEvidenceReducer(clock = clock, policy = config.toEvidencePolicy())
    private val closed = AtomicBoolean(false)
    private val sessionEpochCounter = AtomicLong(1L)
    private val eventIdCounter = AtomicLong(1L)
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<ProbeCacheKey, CachedOutcome>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ProbeCacheKey, CachedOutcome>?): Boolean =
            size > MAX_CACHED_TARGETS
    }
    private val historyLock = Any()
    private val history = object : LinkedHashMap<ProbeCacheKey, PluginCommentProbeHistoryEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<ProbeCacheKey, PluginCommentProbeHistoryEntry>?
        ): Boolean = size > MAX_HISTORY_ENTRIES
    }

    override fun isAutoCheckOnSendEnabled(): Boolean = config.autoCheckOnSend

    override fun delayedRecheckDelayMillis(): Long = config.delayedRecheckDelayMillis

    override fun recentHistory(limit: Int): List<PluginCommentProbeHistoryEntry> {
        val capped = limit.coerceIn(1, MAX_HISTORY_ENTRIES)
        synchronized(historyLock) {
            return history.values.toList().asReversed().take(capped)
        }
    }

    override fun clearHistory() {
        synchronized(historyLock) { history.clear() }
    }

    override fun probe(
        target: PluginCommentProbeTarget,
        cancellation: PluginCommentProbeCancellation
    ): PluginCommentProbeResult {
        if (closed.get() || cancellation.isCancelled) {
            return cancelledResult(target)
        }
        val identity = toIdentity(target) ?: return PluginCommentProbeResult(
            verdict = PluginCommentVisibilityVerdict.INSUFFICIENT_EVIDENCE,
            failure = PluginCommentProbeFailure.CONTRACT_MISMATCH,
            freshnessWindowMs = config.freshnessWindowMillis,
            seenInCurrentView = target.seenInCurrentView,
            filteredLocally = target.filteredLocally
        )
        val isRoot = identity.targetCommentId == identity.rootCommentId
        val cacheKey = ProbeCacheKey(target.replyType, target.oid, target.rootRpid, target.targetRpid)

        val bypassCache = target.forceRefresh ||
            target.sendReceiptCode != null ||
            target.probeMode == PluginCommentProbeMode.MANUAL_DEEP ||
            target.probeMode == PluginCommentProbeMode.POST_SEND_INITIAL ||
            target.probeMode == PluginCommentProbeMode.POST_SEND_RECHECK

        if (!bypassCache) {
            val cached = synchronized(cacheLock) { cache[cacheKey] }
            if (cached != null) {
                val refreshed = reducer.refresh(cached.state)
                val ageMs = refreshed.clockHighWaterMillis - cached.recordedAtMillis
                if (refreshed.freshness == EvidenceFreshness.FRESH &&
                    ageMs in 0L..CACHE_REUSE_WINDOW_MS.coerceAtMost(config.freshnessWindowMillis) &&
                    isCacheableVerdict(refreshed.assessment)
                ) {
                    val result = toResult(
                        state = refreshed,
                        failure = cached.failure,
                        totalExpectedPages = cached.totalExpectedPages,
                        seenInCurrentView = target.seenInCurrentView || refreshed.currentViewSeenAtMillis >= 0L,
                        filteredLocally = resolveFilteredLocally(target.filteredLocally, refreshed),
                        isRootComment = isRoot,
                        fromCache = true,
                        threadHealth = cached.threadHealth,
                        probeStrategy = "cache",
                        previousVerdict = cached.previousVerdict,
                        observedAtEpochMs = cached.observedAtEpochMs
                    )
                    return result
                }
            }
        }

        val cancelledFlag = AtomicBoolean(false)
        val delayLatch = CountDownLatch(1)
        val activeConnection = AtomicReference<HttpURLConnection?>(null)
        cancellation.onCancel {
            cancelledFlag.set(true)
            delayLatch.countDown()
            val conn = activeConnection.getAndSet(null)
            if (conn != null) {
                try {
                    Thread({
                        try {
                            conn.disconnect()
                        } catch (_: Throwable) {
                        }
                    }, "BIL-CvAbort").apply { isDaemon = true }.start()
                } catch (_: Throwable) {
                }
            }
        }
        fun isAborted(): Boolean =
            closed.get() || cancelledFlag.get() || cancellation.isCancelled || Thread.currentThread().isInterrupted

        val epoch = sessionEpochCounter.getAndIncrement()
        var state = reducer.initialState(identity, epoch)

        // 1. Feed local host receipt / visibility / filter signals first.
        val receiptCode = target.sendReceiptCode
        if (receiptCode != null) {
            val accepted = target.sendAccepted ?: (receiptCode == 0)
            state = reducer.reduce(
                state,
                CommentEvidenceEvent.SendReceiptObserved(
                    eventId = eventIdCounter.getAndIncrement(),
                    identity = identity,
                    sessionEpoch = epoch,
                    observedAtMillis = clock.nowMillis().coerceAtLeast(state.sessionStartedAtMillis),
                    status = if (accepted) SendReceiptStatus.ACCEPTED else SendReceiptStatus.REJECTED,
                    platformCode = receiptCode
                )
            ).state
            if (!accepted) {
                val nowEpoch = wallClockMillis()
                val rejected = toResult(
                    state = state,
                    failure = PluginCommentProbeFailure.NONE,
                    totalExpectedPages = null,
                    seenInCurrentView = target.seenInCurrentView,
                    filteredLocally = target.filteredLocally,
                    isRootComment = isRoot,
                    fromCache = false,
                    threadHealth = PluginCommentThreadHealth.UNKNOWN,
                    probeStrategy = "send_receipt",
                    previousVerdict = null,
                    observedAtEpochMs = nowEpoch
                )
                return recordHistoryAndReturn(cacheKey, identity, target, rejected)
            }
        }

        if (target.seenInCurrentView) {
            state = reducer.reduce(
                state,
                CommentEvidenceEvent.TargetSighted(
                    eventId = eventIdCounter.getAndIncrement(),
                    identity = identity,
                    sessionEpoch = epoch,
                    observedAtMillis = clock.nowMillis().coerceAtLeast(state.sessionStartedAtMillis),
                    perspective = ObservationPerspective.CURRENT_VIEW,
                    targetPresent = true
                )
            ).state
        }
        val localFiltered = target.filteredLocally
        if (localFiltered != null) {
            state = reducer.reduce(
                state,
                CommentEvidenceEvent.LocalFilterObserved(
                    eventId = eventIdCounter.getAndIncrement(),
                    identity = identity,
                    sessionEpoch = epoch,
                    observedAtMillis = clock.nowMillis().coerceAtLeast(state.sessionStartedAtMillis),
                    filteredLocally = localFiltered
                )
            ).state
        }
        if (target.platformMarkedInvisible == true) {
            state = reducer.reduce(
                state,
                CommentEvidenceEvent.PlatformStateObserved(
                    eventId = eventIdCounter.getAndIncrement(),
                    identity = identity,
                    sessionEpoch = epoch,
                    observedAtMillis = clock.nowMillis().coerceAtLeast(state.sessionStartedAtMillis),
                    state = ExplicitPlatformState.SELF_ONLY
                )
            ).state
        }

        var failure = PluginCommentProbeFailure.NONE
        var totalExpectedPages: Int? = null
        var platformCode: Int? = null
        var threadHealth = PluginCommentThreadHealth.UNKNOWN
        val strategies = ArrayList<String>(4)
        var seekSucceededCleanly = false
        var resolvedPositivelyOrExplicitly = false

        // 2. Primary targeted lookup via `/x/v2/reply/main?seek_rpid=...` (works for both roots & deep sub-replies).
        if (isAborted()) return cancelledResult(target, isRoot)
        strategies += "seek_main"
        val seekFirst = probe.fetchMainSeek(
            replyType = target.replyType,
            oid = target.oid,
            seekRpid = target.targetRpid,
            mode = BilibiliPublicReplyProbe.MODE_TIME,
            pageSize = 5,
            isAborted = ::isAborted,
            activeConnection = activeConnection
        )
        val shouldTryHotMode = !isAborted() && (
            (seekFirst is MainSeekFetchResult.Failed &&
                seekFirst.failure == ObservationFailureKind.CONTRACT_MISMATCH) ||
                (seekFirst is MainSeekFetchResult.Ok &&
                    !seekFirst.found &&
                    seekFirst.threadHealth != PluginCommentThreadHealth.INPUT_DISABLED)
            )
        val seekResult = if (shouldTryHotMode) {
            val seekHot = probe.fetchMainSeek(
                replyType = target.replyType,
                oid = target.oid,
                seekRpid = target.targetRpid,
                mode = BilibiliPublicReplyProbe.MODE_HOT,
                pageSize = 5,
                isAborted = ::isAborted,
                activeConnection = activeConnection
            )
            when {
                seekHot is MainSeekFetchResult.Ok && seekHot.found -> seekHot
                seekHot is MainSeekFetchResult.Ok && seekFirst !is MainSeekFetchResult.Ok -> seekHot
                seekFirst is MainSeekFetchResult.Ok && seekHot is MainSeekFetchResult.Ok ->
                    if (seekHot.topCount > seekFirst.topCount ||
                        (seekFirst.threadHealth == PluginCommentThreadHealth.UNKNOWN &&
                            seekHot.threadHealth != PluginCommentThreadHealth.UNKNOWN)
                    ) seekHot else seekFirst
                else -> seekFirst
            }
        } else {
            seekFirst
        }
        if (isAborted()) return cancelledResult(target, isRoot)

        when (seekResult) {
            is MainSeekFetchResult.Ok -> {
                threadHealth = seekResult.threadHealth
                seekSucceededCleanly = seekResult.topCount > 0 &&
                    threadHealth != PluginCommentThreadHealth.INPUT_DISABLED
                val now = clock.nowMillis().coerceAtLeast(state.sessionStartedAtMillis)
                if (seekResult.found) {
                    resolvedPositivelyOrExplicitly = true
                    totalExpectedPages = 1
                    state = if (seekResult.targetInvisible) {
                        reducer.reduce(
                            state,
                            CommentEvidenceEvent.PlatformStateObserved(
                                eventId = eventIdCounter.getAndIncrement(),
                                identity = identity,
                                sessionEpoch = epoch,
                                observedAtMillis = now,
                                state = ExplicitPlatformState.SELF_ONLY
                            )
                        ).state
                    } else {
                        reducer.reduce(
                            state,
                            CommentEvidenceEvent.TargetSighted(
                                eventId = eventIdCounter.getAndIncrement(),
                                identity = identity,
                                sessionEpoch = epoch,
                                observedAtMillis = now,
                                perspective = ObservationPerspective.INDEPENDENT_PUBLIC,
                                targetPresent = true
                            )
                        ).state
                    }
                } else if (threadHealth == PluginCommentThreadHealth.INPUT_DISABLED) {
                    failure = PluginCommentProbeFailure.ACCESS_UNAVAILABLE
                }
            }
            is MainSeekFetchResult.Failed -> {
                failure = mapFailure(seekResult.failure)
                platformCode = seekResult.platformCode
            }
        }

        // 3. Cross-check with `/x/v2/reply/reply` (pn=1, ps=20) whenever seek_rpid did not positively confirm.
        if (!resolvedPositivelyOrExplicitly) {
            if (isAborted()) return cancelledResult(target, isRoot)
            if (config.pageDelayMillis > 0L) {
                val cancelledDuringWait = try {
                    delayLatch.await(config.pageDelayMillis, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    true
                }
                if (cancelledDuringWait || isAborted()) return cancelledResult(target, isRoot)
            }
            strategies += "reply_thread"
            val threadResp = probe.fetchThreadPage(
                replyType = target.replyType,
                oid = target.oid,
                rootRpid = target.rootRpid,
                pageNum = 1,
                pageSize = if (isRoot) 1 else config.pageSize,
                isAborted = ::isAborted,
                activeConnection = activeConnection
            )
            if (isAborted()) return cancelledResult(target, isRoot)

            when (threadResp) {
                is PublicReplyFetchResult.ExplicitRemoved -> {
                    resolvedPositivelyOrExplicitly = true
                    failure = PluginCommentProbeFailure.NONE
                    platformCode = threadResp.platformCode
                    state = reducer.reduce(
                        state,
                        CommentEvidenceEvent.PlatformStateObserved(
                            eventId = eventIdCounter.getAndIncrement(),
                            identity = identity,
                            sessionEpoch = epoch,
                            observedAtMillis = clock.nowMillis().coerceAtLeast(state.sessionStartedAtMillis),
                            state = ExplicitPlatformState.REMOVED,
                            platformCode = threadResp.platformCode
                        )
                    ).state
                }
                is PublicReplyFetchResult.Ok -> {
                    val now = clock.nowMillis().coerceAtLeast(state.sessionStartedAtMillis)
                    if (isRoot) {
                        totalExpectedPages = 1
                        if (threadResp.rootRpid == identity.targetCommentId) {
                            resolvedPositivelyOrExplicitly = true
                            failure = PluginCommentProbeFailure.NONE
                            state = if (threadResp.rootInvisible) {
                                reducer.reduce(
                                    state,
                                    CommentEvidenceEvent.PlatformStateObserved(
                                        eventId = eventIdCounter.getAndIncrement(),
                                        identity = identity,
                                        sessionEpoch = epoch,
                                        observedAtMillis = now,
                                        state = ExplicitPlatformState.SELF_ONLY
                                    )
                                ).state
                            } else {
                                reducer.reduce(
                                    state,
                                    CommentEvidenceEvent.TargetSighted(
                                        eventId = eventIdCounter.getAndIncrement(),
                                        identity = identity,
                                        sessionEpoch = epoch,
                                        observedAtMillis = now,
                                        perspective = ObservationPerspective.INDEPENDENT_PUBLIC,
                                        targetPresent = true
                                    )
                                ).state
                            }
                        } else {
                            // code=0 with data.root == null -> conservative complete negative scan (never fabricate deletion).
                            failure = PluginCommentProbeFailure.NONE
                            state = reducer.reduce(
                                state,
                                CommentEvidenceEvent.PageObserved(
                                    eventId = eventIdCounter.getAndIncrement(),
                                    identity = identity,
                                    sessionEpoch = epoch,
                                    observedAtMillis = now,
                                    perspective = ObservationPerspective.INDEPENDENT_PUBLIC,
                                    pageIndex = 0,
                                    itemCount = 0,
                                    targetPresent = false,
                                    hasMore = false,
                                    cursorContinuous = true
                                )
                            ).state
                            resolvedPositivelyOrExplicitly = true
                        }
                    } else {
                        val size = threadResp.pageSize?.takeIf { it > 0 } ?: config.pageSize
                        val total = threadResp.totalCount
                        if (total != null) {
                            totalExpectedPages = ((total.toLong() + size.toLong() - 1L) / size.toLong())
                                .coerceAtLeast(1L)
                                .coerceAtMost(Int.MAX_VALUE.toLong())
                                .toInt()
                        }
                        val foundOnPage1 = identity.targetCommentId in threadResp.replyRpids
                        if (foundOnPage1) {
                            resolvedPositivelyOrExplicitly = true
                            failure = PluginCommentProbeFailure.NONE
                            state = if (identity.targetCommentId in threadResp.invisibleRpids) {
                                reducer.reduce(
                                    state,
                                    CommentEvidenceEvent.PlatformStateObserved(
                                        eventId = eventIdCounter.getAndIncrement(),
                                        identity = identity,
                                        sessionEpoch = epoch,
                                        observedAtMillis = now,
                                        state = ExplicitPlatformState.SELF_ONLY
                                    )
                                ).state
                            } else {
                                reducer.reduce(
                                    state,
                                    CommentEvidenceEvent.TargetSighted(
                                        eventId = eventIdCounter.getAndIncrement(),
                                        identity = identity,
                                        sessionEpoch = epoch,
                                        observedAtMillis = now,
                                        perspective = ObservationPerspective.INDEPENDENT_PUBLIC,
                                        targetPresent = true
                                    )
                                ).state
                            }
                        } else {
                            // 4. Optional conversation-chain lookup via `/x/v2/reply/dialog/cursor` when dialogId is known.
                            var foundInDialog = false
                            var invisibleInDialog = false
                            if (target.dialogId > 0L && !isAborted()) {
                                strategies += "dialog"
                                when (
                                    val dlg = probe.fetchDialogCursor(
                                        replyType = target.replyType,
                                        oid = target.oid,
                                        rootRpid = target.rootRpid,
                                        dialogId = target.dialogId,
                                        size = 20,
                                        isAborted = ::isAborted,
                                        activeConnection = activeConnection
                                    )
                                ) {
                                    is DialogCursorFetchResult.Ok -> {
                                        if (identity.targetCommentId in dlg.replyRpids) {
                                            foundInDialog = true
                                            invisibleInDialog = identity.targetCommentId in dlg.invisibleRpids
                                        }
                                    }
                                    is DialogCursorFetchResult.Failed -> Unit
                                }
                            }
                            if (isAborted()) return cancelledResult(target, isRoot)
                            val postNow = clock.nowMillis().coerceAtLeast(state.sessionStartedAtMillis)
                            if (foundInDialog) {
                                resolvedPositivelyOrExplicitly = true
                                failure = PluginCommentProbeFailure.NONE
                                state = if (invisibleInDialog) {
                                    reducer.reduce(
                                        state,
                                        CommentEvidenceEvent.PlatformStateObserved(
                                            eventId = eventIdCounter.getAndIncrement(),
                                            identity = identity,
                                            sessionEpoch = epoch,
                                            observedAtMillis = postNow,
                                            state = ExplicitPlatformState.SELF_ONLY
                                        )
                                    ).state
                                } else {
                                    reducer.reduce(
                                        state,
                                        CommentEvidenceEvent.TargetSighted(
                                            eventId = eventIdCounter.getAndIncrement(),
                                            identity = identity,
                                            sessionEpoch = epoch,
                                            observedAtMillis = postNow,
                                            perspective = ObservationPerspective.INDEPENDENT_PUBLIC,
                                            targetPresent = true
                                        )
                                    ).state
                                }
                            } else {
                                val page1CoversAll = threadResp.itemCount == 0 ||
                                    (total != null && total.toLong() <= size.toLong()) ||
                                    (total == null && threadResp.itemCount < size)
                                if (threadHealth == PluginCommentThreadHealth.INPUT_DISABLED) {
                                    failure = PluginCommentProbeFailure.ACCESS_UNAVAILABLE
                                } else if (seekSucceededCleanly || page1CoversAll) {
                                    // Server-side seek_rpid returned code=0 without finding target AND thread is reachable,
                                    // OR the entire sub-reply thread fits within page 1 without finding target.
                                    failure = PluginCommentProbeFailure.NONE
                                    state = reducer.reduce(
                                        state,
                                        CommentEvidenceEvent.PageObserved(
                                            eventId = eventIdCounter.getAndIncrement(),
                                            identity = identity,
                                            sessionEpoch = epoch,
                                            observedAtMillis = postNow,
                                            perspective = ObservationPerspective.INDEPENDENT_PUBLIC,
                                            pageIndex = 0,
                                            itemCount = threadResp.itemCount,
                                            targetPresent = false,
                                            hasMore = false,
                                            cursorContinuous = true
                                        )
                                    ).state
                                    resolvedPositivelyOrExplicitly = true
                                } else {
                                    // seek_rpid failed AND page 1 did not cover the whole sub-reply thread -> insufficient evidence.
                                    state = reducer.reduce(
                                        state,
                                        CommentEvidenceEvent.PageObserved(
                                            eventId = eventIdCounter.getAndIncrement(),
                                            identity = identity,
                                            sessionEpoch = epoch,
                                            observedAtMillis = postNow,
                                            perspective = ObservationPerspective.INDEPENDENT_PUBLIC,
                                            pageIndex = 0,
                                            itemCount = threadResp.itemCount,
                                            targetPresent = false,
                                            hasMore = true,
                                            cursorContinuous = true
                                        )
                                    ).state
                                    if (seekResult is MainSeekFetchResult.Failed) {
                                        state = reducer.reduce(
                                            state,
                                            CommentEvidenceEvent.ObservationFailed(
                                                eventId = eventIdCounter.getAndIncrement(),
                                                identity = identity,
                                                sessionEpoch = epoch,
                                                observedAtMillis = postNow,
                                                scope = ObservationPerspective.INDEPENDENT_PUBLIC,
                                                failure = seekResult.failure,
                                                pageIndex = 1
                                            )
                                        ).state
                                    }
                                }
                            }
                        }
                    }
                }
                is PublicReplyFetchResult.AnonymousPageLimit -> {
                    state = reducer.reduce(
                        state,
                        CommentEvidenceEvent.ObservationFailed(
                            eventId = eventIdCounter.getAndIncrement(),
                            identity = identity,
                            sessionEpoch = epoch,
                            observedAtMillis = clock.nowMillis().coerceAtLeast(state.sessionStartedAtMillis),
                            scope = ObservationPerspective.INDEPENDENT_PUBLIC,
                            failure = ObservationFailureKind.ACCESS_UNAVAILABLE,
                            pageIndex = 1
                        )
                    ).state
                    if (failure == PluginCommentProbeFailure.NONE) {
                        failure = PluginCommentProbeFailure.ACCESS_UNAVAILABLE
                    }
                }
                is PublicReplyFetchResult.Failed -> {
                    if (isAborted()) return cancelledResult(target, isRoot)
                    if (failure == PluginCommentProbeFailure.NONE) {
                        failure = mapFailure(threadResp.failure)
                        platformCode = threadResp.platformCode
                    }
                    state = reducer.reduce(
                        state,
                        CommentEvidenceEvent.ObservationFailed(
                            eventId = eventIdCounter.getAndIncrement(),
                            identity = identity,
                            sessionEpoch = epoch,
                            observedAtMillis = clock.nowMillis().coerceAtLeast(state.sessionStartedAtMillis),
                            scope = ObservationPerspective.INDEPENDENT_PUBLIC,
                            failure = threadResp.failure,
                            pageIndex = 0
                        )
                    ).state
                }
            }
        }

        // 5. Secondary root fallback via `/x/v2/reply/jump` when both main?seek_rpid and reply/reply failed.
        if (!resolvedPositivelyOrExplicitly && isRoot && failure != PluginCommentProbeFailure.NONE && !isAborted()) {
            strategies += "jump"
            when (
                val jumpResp = probe.fetchJumpPage(
                    replyType = target.replyType,
                    oid = target.oid,
                    targetRpid = target.targetRpid,
                    pageSize = 5,
                    isAborted = ::isAborted,
                    activeConnection = activeConnection
                )
            ) {
                is JumpPageFetchResult.Ok -> {
                    if (jumpResp.found) {
                        failure = PluginCommentProbeFailure.NONE
                        totalExpectedPages = 1
                        val now = clock.nowMillis().coerceAtLeast(state.sessionStartedAtMillis)
                        state = if (jumpResp.targetInvisible) {
                            reducer.reduce(
                                state,
                                CommentEvidenceEvent.PlatformStateObserved(
                                    eventId = eventIdCounter.getAndIncrement(),
                                    identity = identity,
                                    sessionEpoch = epoch,
                                    observedAtMillis = now,
                                    state = ExplicitPlatformState.SELF_ONLY
                                )
                            ).state
                        } else {
                            reducer.reduce(
                                state,
                                CommentEvidenceEvent.TargetSighted(
                                    eventId = eventIdCounter.getAndIncrement(),
                                    identity = identity,
                                    sessionEpoch = epoch,
                                    observedAtMillis = now,
                                    perspective = ObservationPerspective.INDEPENDENT_PUBLIC,
                                    targetPresent = true
                                )
                            ).state
                        }
                    }
                }
                is JumpPageFetchResult.Failed -> Unit
            }
        }

        val nowEpoch = wallClockMillis()
        val rawResult = toResult(
            state = state,
            failure = failure,
            totalExpectedPages = totalExpectedPages,
            seenInCurrentView = target.seenInCurrentView || state.currentViewSeenAtMillis >= 0L,
            filteredLocally = resolveFilteredLocally(target.filteredLocally, state),
            isRootComment = isRoot,
            fromCache = false,
            threadHealth = threadHealth,
            probeStrategy = strategies.joinToString("+"),
            previousVerdict = null,
            observedAtEpochMs = nowEpoch
        )
        val withCode = if (platformCode != null && rawResult.platformCode == null) {
            rawResult.copy(platformCode = platformCode)
        } else {
            rawResult
        }
        val finalResult = recordHistoryAndReturn(cacheKey, identity, target, withCode)

        if (failure == PluginCommentProbeFailure.NONE && isCacheableVerdict(state.assessment)) {
            synchronized(cacheLock) {
                if (!closed.get()) {
                    cache[cacheKey] = CachedOutcome(
                        state = state,
                        recordedAtMillis = state.clockHighWaterMillis,
                        failure = failure,
                        totalExpectedPages = totalExpectedPages,
                        threadHealth = threadHealth,
                        previousVerdict = finalResult.previousVerdict,
                        observedAtEpochMs = nowEpoch
                    )
                }
            }
        }

        return finalResult
    }

    override fun invalidateSession() {
        synchronized(cacheLock) { cache.clear() }
        fingerprint.invalidate()
    }

    override fun close() {
        closed.set(true)
        synchronized(cacheLock) { cache.clear() }
        synchronized(historyLock) { history.clear() }
        fingerprint.invalidate()
    }

    private fun recordHistoryAndReturn(
        cacheKey: ProbeCacheKey,
        identity: DiscussionIdentity,
        target: PluginCommentProbeTarget,
        result: PluginCommentProbeResult
    ): PluginCommentProbeResult {
        if (result.failure == PluginCommentProbeFailure.CANCELLED) return result
        val updated = synchronized(historyLock) {
            val prev = history[cacheKey]
            val prevVerdict = prev?.verdict?.takeIf { it != result.verdict }
            val recheckCount = if (prev != null) prev.recheckCount + 1 else 0
            if (!closed.get()) {
                history[cacheKey] = PluginCommentProbeHistoryEntry(
                    replyType = target.replyType,
                    oid = target.oid,
                    rootRpid = identity.rootCommentId,
                    targetRpid = identity.targetCommentId,
                    verdict = result.verdict,
                    failure = result.failure,
                    threadHealth = result.threadHealth,
                    observedAtEpochMs = result.observedAtEpochMs,
                    recheckCount = recheckCount,
                    verdictChanged = prevVerdict != null,
                    previousVerdict = prevVerdict
                )
            }
            if (prevVerdict != null) result.copy(previousVerdict = prevVerdict) else result
        }
        return updated
    }

    private fun toResult(
        state: CommentEvidenceState,
        failure: PluginCommentProbeFailure,
        totalExpectedPages: Int?,
        seenInCurrentView: Boolean,
        filteredLocally: Boolean?,
        isRootComment: Boolean,
        fromCache: Boolean,
        threadHealth: PluginCommentThreadHealth,
        probeStrategy: String,
        previousVerdict: PluginCommentVisibilityVerdict?,
        observedAtEpochMs: Long
    ): PluginCommentProbeResult {
        val publicFound = state.lastPublicPositiveAtMillis >= 0L || state.pagination.targetFoundInCoveredPages
        val verdict = when {
            state.assessment == EvidenceAssessment.OBSERVED_PUBLIC ->
                PluginCommentVisibilityVerdict.PUBLIC_VISIBLE
            state.assessment == EvidenceAssessment.NOT_SEEN_IN_COMPLETE_PUBLIC_SCAN ->
                PluginCommentVisibilityVerdict.NOT_SEEN_IN_COMPLETE_SCAN
            state.assessment == EvidenceAssessment.EXPLICIT_REMOVED ->
                PluginCommentVisibilityVerdict.PLATFORM_REMOVED
            state.assessment == EvidenceAssessment.EXPLICIT_SELF_ONLY ->
                PluginCommentVisibilityVerdict.PLATFORM_SELF_ONLY
            state.assessment == EvidenceAssessment.SEND_REJECTED ->
                PluginCommentVisibilityVerdict.SEND_REJECTED
            state.assessment == EvidenceAssessment.CONFLICTING_EVIDENCE ->
                PluginCommentVisibilityVerdict.CONFLICTING_EVIDENCE
            state.assessment == EvidenceAssessment.STALE_EVIDENCE ->
                PluginCommentVisibilityVerdict.STALE_EVIDENCE
            state.assessment == EvidenceAssessment.REVOKED ->
                PluginCommentVisibilityVerdict.REVOKED
            failure != PluginCommentProbeFailure.NONE ->
                PluginCommentVisibilityVerdict.INSUFFICIENT_EVIDENCE
            state.assessment == EvidenceAssessment.OBSERVED_CURRENT_VIEW ->
                if (state.pagination.coveredPages > 0 && !state.pagination.completeThreadCovered) {
                    PluginCommentVisibilityVerdict.INSUFFICIENT_EVIDENCE
                } else {
                    PluginCommentVisibilityVerdict.CURRENT_VIEW_ONLY
                }
            else -> PluginCommentVisibilityVerdict.INSUFFICIENT_EVIDENCE
        }
        val covered = if (publicFound) maxOf(1, state.pagination.coveredPages) else state.pagination.coveredPages
        val complete = if (publicFound) true else state.pagination.completeThreadCovered
        val appealSupported = verdict == PluginCommentVisibilityVerdict.PLATFORM_SELF_ONLY ||
            verdict == PluginCommentVisibilityVerdict.PLATFORM_REMOVED ||
            (verdict == PluginCommentVisibilityVerdict.NOT_SEEN_IN_COMPLETE_SCAN && seenInCurrentView)
        return PluginCommentProbeResult(
            verdict = verdict,
            failure = failure,
            freshnessWindowMs = config.freshnessWindowMillis,
            seenInCurrentView = seenInCurrentView,
            filteredLocally = filteredLocally,
            coveredPages = covered,
            totalExpectedPages = totalExpectedPages,
            completeScan = complete,
            targetFoundPublic = publicFound,
            isRootComment = isRootComment,
            platformCode = state.platformCode,
            fromCache = fromCache,
            threadHealth = threadHealth,
            probeStrategy = probeStrategy,
            previousVerdict = previousVerdict,
            observedAtEpochMs = observedAtEpochMs,
            appealSupported = appealSupported
        )
    }

    private fun cancelledResult(
        target: PluginCommentProbeTarget,
        isRootComment: Boolean = target.targetRpid == target.rootRpid
    ) = PluginCommentProbeResult(
        verdict = PluginCommentVisibilityVerdict.INSUFFICIENT_EVIDENCE,
        failure = PluginCommentProbeFailure.CANCELLED,
        freshnessWindowMs = config.freshnessWindowMillis,
        seenInCurrentView = target.seenInCurrentView,
        filteredLocally = target.filteredLocally,
        isRootComment = isRootComment
    )

    private fun resolveFilteredLocally(explicit: Boolean?, state: CommentEvidenceState): Boolean? =
        explicit ?: when (state.localFilterStatus) {
            LocalFilterStatus.FILTERED_LOCALLY -> true
            LocalFilterStatus.NOT_FILTERED_LOCALLY -> false
            LocalFilterStatus.UNKNOWN -> null
        }

    private fun isCacheableVerdict(assessment: EvidenceAssessment): Boolean = when (assessment) {
        EvidenceAssessment.OBSERVED_PUBLIC,
        EvidenceAssessment.NOT_SEEN_IN_COMPLETE_PUBLIC_SCAN,
        EvidenceAssessment.EXPLICIT_REMOVED,
        EvidenceAssessment.EXPLICIT_SELF_ONLY -> true
        else -> false
    }

    private data class ProbeCacheKey(
        val replyType: Long,
        val oid: Long,
        val rootRpid: Long,
        val targetRpid: Long
    )

    private data class CachedOutcome(
        val state: CommentEvidenceState,
        val recordedAtMillis: Long,
        val failure: PluginCommentProbeFailure,
        val totalExpectedPages: Int?,
        val threadHealth: PluginCommentThreadHealth,
        val previousVerdict: PluginCommentVisibilityVerdict?,
        val observedAtEpochMs: Long
    )

    companion object {
        const val MAX_CACHED_TARGETS = 64
        const val MAX_HISTORY_ENTRIES = 64
        const val CACHE_REUSE_WINDOW_MS = 30_000L

        internal fun toIdentity(target: PluginCommentProbeTarget): DiscussionIdentity? {
            if (target.replyType < 0L || target.oid <= 0L || target.rootRpid <= 0L || target.targetRpid <= 0L) {
                return null
            }
            val kind = when (target.replyType) {
                1L -> SubjectKind.VIDEO
                12L -> SubjectKind.ARTICLE
                11L, 17L -> SubjectKind.DYNAMIC
                else -> SubjectKind.OTHER
            }
            return DiscussionIdentity(
                subjectKind = kind,
                subjectId = target.oid,
                rootCommentId = target.rootRpid,
                targetCommentId = target.targetRpid
            )
        }

        private fun mapFailure(kind: ObservationFailureKind): PluginCommentProbeFailure = when (kind) {
            ObservationFailureKind.NETWORK -> PluginCommentProbeFailure.NETWORK
            ObservationFailureKind.TIMEOUT -> PluginCommentProbeFailure.TIMEOUT
            ObservationFailureKind.HTTP_ERROR -> PluginCommentProbeFailure.HTTP_ERROR
            ObservationFailureKind.RATE_LIMITED -> PluginCommentProbeFailure.RATE_LIMITED
            ObservationFailureKind.PARSE_ERROR -> PluginCommentProbeFailure.PARSE_ERROR
            ObservationFailureKind.CONTRACT_MISMATCH -> PluginCommentProbeFailure.CONTRACT_MISMATCH
            ObservationFailureKind.ACCESS_UNAVAILABLE -> PluginCommentProbeFailure.ACCESS_UNAVAILABLE
            ObservationFailureKind.UNKNOWN -> PluginCommentProbeFailure.UNKNOWN
        }

        private fun defaultMonotonicClock(): MonotonicClock {
            val baseNanos = System.nanoTime()
            return MonotonicClock {
                val delta = System.nanoTime() - baseNanos
                if (delta <= 0L) 0L else delta / 1_000_000L
            }
        }
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf.chronos

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 治理宿主 Chronos（弹幕/字幕/互动覆盖层引擎）在静止态与无可见内容态的高频空转：
 *
 * 1. 视频暂停或播完停在重播页（`playbackRate <= 0`）：
 *    在稳定 [PAUSE_SETTLE_MS]（1500ms）后仅对当前单实例 `ChronosView` 调用 `setMaximumFrameRate`
 *    降至保底帧率 [PAUSED_FALLBACK_MAX_FPS]（`2.0f`，削减 96.7% 空转帧且单帧上限 500ms 严格低于
 *    JS `PREPROCESS_TIMEOUT = 800ms`），保留画面静止弹幕与字幕，不触碰进程全局静态帧调度；
 *    在所有触控/手势 RPC、播控栏、开关弹幕/字幕/配置、字幕样式刷新、发弹幕或继续播放前按代次立即恢复原帧率，
 *    手势被弹幕弹窗消费后延长至 [GESTURE_HANDLED_WAKE_MS]（6.5s）完整覆盖 5s 弹窗生命周期。
 * 2. 点播视频播放中关闭弹幕（`DanmakuState.OFF` / `switchState == 3`）且**全部保护性覆盖层检查完备**（fail-closed）
 *    并确认无字幕、护眼、听视频、章节引导、指令/投票弹幕、运营卡、素材卡、关注卡、契约卡、PUGV 水印、
 *    全屏在线人数与互动覆盖层且稳定 [DANMAKU_OFF_SETTLE_MS]（1500ms）后，方允许暂停 `ViewCoordinator`；
 *    开/关弹幕、开/关非弹幕覆盖层（保证清屏帧提交）、刷新字幕样式或主动交互均按代次安全唤醒。
 *
 * 线程与生命周期纪律：
 * - 所有延迟调度与主线程执行入口均包裹 [HostThreadGuard]，杜绝异常逃逸杀进程；
 * - 每个 `ViewState` 以单调递增 `maxFpsGeneration` / `deepSleepGeneration` 校验主线程异步落盘顺序，
 *   根除主线程同步唤醒与后台线程延迟 `post` 交错引起的 ABA 状态反转。
 */
internal class HostChronosIdleGuard(
    deepSleepAllowed: Boolean = false,
    private val nowMs: () -> Long = { SystemClock.uptimeMillis() },
    private val scheduleOnMain: (Long, () -> Unit) -> Runnable = { delayMs, block ->
        DefaultMainScheduler.schedule(delayMs, "host.chronos.idle.eval", block)
    },
    private val cancelOnMain: (Runnable) -> Unit = DefaultMainScheduler::cancel,
    private val runOnMain: (() -> Unit) -> Unit = { block ->
        DefaultMainScheduler.runOrPost("host.chronos.idle.apply", block)
    },
    private val applyMaxFps: (chronosView: Any, fps: Float) -> Unit,
    private val applyCoordinatorVisibility: (coordinator: Any, visible: Boolean) -> Unit,
    private val onFirstObserved: (() -> Unit)? = null,
    private val onFirstPausedThrottle: (() -> Unit)? = null,
    private val onFirstDeepSleep: (() -> Unit)? = null,
    private val onViewReleased: (() -> Unit)? = null
) {
    private object DefaultMainScheduler {
        private val mainHandler = Handler(Looper.getMainLooper())

        fun schedule(delayMs: Long, key: String, block: () -> Unit): Runnable {
            val guarded = HostThreadGuard.runnable(key, block)
            if (delayMs <= 0L) {
                mainHandler.post(guarded)
            } else {
                mainHandler.postDelayed(guarded, delayMs)
            }
            return guarded
        }

        fun cancel(task: Runnable) {
            mainHandler.removeCallbacks(task)
        }

        fun runOrPost(key: String, block: () -> Unit) {
            val guarded = HostThreadGuard.runnable(key, block)
            if (Looper.myLooper() == Looper.getMainLooper()) {
                guarded.run()
            } else {
                mainHandler.post(guarded)
            }
        }
    }

    private sealed class Action {
        class SetMaxFps(
            val viewRef: WeakReference<Any>,
            val fps: Float,
            val generation: Long
        ) : Action()

        class SetCoordinatorVisible(
            val viewRef: WeakReference<Any>,
            val coordinatorRef: WeakReference<Any>,
            val visible: Boolean,
            val generation: Long
        ) : Action()

        class ScheduleEval(val delayMs: Long, val viewRef: WeakReference<Any>, val evalGeneration: Long) : Action()
        class CancelEval(val task: Runnable) : Action()
    }

    private class ViewState(
        view: Any,
        coordinator: Any?
    ) {
        val viewRef = WeakReference(view)
        var coordinatorRef: WeakReference<Any>? = coordinator?.let(::WeakReference)
        var attached: Boolean = false
        var hostVisible: Boolean = true
        var hasHostMaxFps: Boolean = false
        var hostMaxFps: Float = 0f
        var ourMaxFpsApplied: Boolean = false
        var ourDeepSleepApplied: Boolean = false
        var maxFpsGeneration: Long = 0L
        var deepSleepGeneration: Long = 0L
        var evalGeneration: Long = 0L
        var wakeUntilMs: Long = 0L
        var sessionRef: WeakReference<SessionState>? = null
        var pendingSession: SessionState? = null
        var pendingEvalTask: Runnable? = null
    }

    private class SessionState {
        var viewRef: WeakReference<Any>? = null
        var clockKnown: Boolean = false
        var isPlaying: Boolean = true
        var pausedSinceMs: Long = 0L
        var danmakuStateKnown: Boolean = false
        var danmakuVisible: Boolean = true
        var danmakuOffSinceMs: Long = 0L
        var sceneBizAllowed: Boolean = false
        var isFullScreen: Boolean = false
        var fullScreenExplicit: Boolean = false

        // 任一非弹幕覆盖层标志为 true 时严禁进入 DEEP_SLEEP（仍保留暂停/播完降频优化）。
        // onlineInfoEnabled 在竖屏半屏（!isFullScreen）下由宿主 JS 隐藏，仅在全屏模式下阻断 DEEP_SLEEP。
        var hasActiveSubtitle: Boolean = false
        var subtitleKnown: Boolean = false
        var eyesProtectionEnabled: Boolean = false
        var forcedChapterGuide: Boolean = false
        var audioOnlyMode: Boolean = false
        var onlineInfoEnabled: Boolean = false
        var pugvActive: Boolean = false
        var hasNonDanmakuViewProgress: Boolean = false
        var hasInteractiveOverlay: Boolean = false

        fun hasAnyNonDanmakuOverlay(): Boolean =
            hasActiveSubtitle ||
                eyesProtectionEnabled ||
                forcedChapterGuide ||
                audioOnlyMode ||
                (isFullScreen && onlineInfoEnabled) ||
                pugvActive ||
                hasNonDanmakuViewProgress ||
                hasInteractiveOverlay

        fun mergeFromPending(pending: SessionState) {
            if (pending.clockKnown && !clockKnown) {
                clockKnown = true
                isPlaying = pending.isPlaying
                pausedSinceMs = pending.pausedSinceMs
            }
            if (pending.danmakuStateKnown && !danmakuStateKnown) {
                danmakuStateKnown = true
                danmakuVisible = pending.danmakuVisible
                danmakuOffSinceMs = pending.danmakuOffSinceMs
            }
            if (pending.fullScreenExplicit && !fullScreenExplicit) {
                fullScreenExplicit = true
                isFullScreen = pending.isFullScreen
            }
            if (pending.subtitleKnown) {
                if (!subtitleKnown || pending.hasActiveSubtitle) {
                    subtitleKnown = true
                    hasActiveSubtitle = hasActiveSubtitle || pending.hasActiveSubtitle
                }
            }
            if (pending.eyesProtectionEnabled) eyesProtectionEnabled = true
            if (pending.forcedChapterGuide) forcedChapterGuide = true
            if (pending.audioOnlyMode) audioOnlyMode = true
            if (pending.onlineInfoEnabled) onlineInfoEnabled = true
            if (pending.pugvActive) pugvActive = true
            if (pending.hasNonDanmakuViewProgress) hasNonDanmakuViewProgress = true
            if (pending.hasInteractiveOverlay) hasInteractiveOverlay = true
        }

        fun resetPerVideoOverlays() {
            // 仅重置明确逐视频下发的卡片/看点/互动层；字幕由 loadSubtitle / setSubtitleReply / onStart 刷新，
            // 避免切集双回调（notifyWorkInfoChanged + updateCurrentWorkChanged）误清刚加载好的下一集字幕。
            forcedChapterGuide = false
            onlineInfoEnabled = false
            pugvActive = false
            hasNonDanmakuViewProgress = false
            hasInteractiveOverlay = false
        }
    }

    private val lock = Any()
    @Volatile
    private var deepSleepEnabled: Boolean = deepSleepAllowed
    private val views = WeakHashMap<Any, ViewState>()
    private val coordinatorToView = WeakHashMap<Any, WeakReference<Any>>()
    private val sessions = WeakHashMap<Any, SessionState>()

    fun setDeepSleepAllowed(allowed: Boolean) {
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            if (deepSleepEnabled == allowed) return
            deepSleepEnabled = allowed
            if (!allowed) {
                for (vs in views.values) {
                    val view = vs.viewRef.get() ?: continue
                    if (vs.ourDeepSleepApplied) {
                        restoreActiveStateLocked(vs, view, actions)
                    }
                }
            }
        }
        executeActions(actions)
    }

    private val internalMaxFpsActive = AtomicInteger(0)
    private val internalMaxFpsGuard = ThreadLocal<Boolean>()
    private val internalVisibilityActive = AtomicInteger(0)
    private val internalVisibilityGuard = ThreadLocal<Boolean>()

    private val reportedObserved = AtomicBoolean(false)
    private val reportedPausedThrottle = AtomicBoolean(false)
    private val reportedDeepSleep = AtomicBoolean(false)

    fun isInternalMaxFpsCall(): Boolean =
        internalMaxFpsActive.get() > 0 && internalMaxFpsGuard.get() == true

    fun isInternalVisibilityCall(): Boolean =
        internalVisibilityActive.get() > 0 && internalVisibilityGuard.get() == true

    fun onChronosViewAttached(view: Any, coordinator: Any?) {
        markObserved()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val vs = getOrCreateViewLocked(view, coordinator)
            vs.attached = true
            vs.hostVisible = true
            vs.ourDeepSleepApplied = false
            vs.deepSleepGeneration++
            vs.wakeUntilMs = maxOf(vs.wakeUntilMs, nowMs() + ATTACH_SETTLE_MS)
            evaluateViewLocked(vs, nowMs(), actions)
        }
        executeActions(actions)
    }

    fun onChronosViewDetached(view: Any) {
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val vs = views[view]
            if (vs != null) {
                cancelPendingEvalLocked(vs, actions)
                vs.attached = false
                vs.hostVisible = false
                vs.ourDeepSleepApplied = false
                vs.deepSleepGeneration++
                if (vs.ourMaxFpsApplied) {
                    vs.ourMaxFpsApplied = false
                    val gen = ++vs.maxFpsGeneration
                    actions.add(Action.SetMaxFps(vs.viewRef, vs.hostMaxFps, gen))
                } else {
                    vs.maxFpsGeneration++
                }
            }
        }
        executeActions(actions)
    }

    fun onChronosViewReleased(view: Any) {
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val vs = views.remove(view)
            if (vs != null) {
                cancelPendingEvalLocked(vs, actions)
                vs.coordinatorRef?.get()?.let { coordinatorToView.remove(it) }
                vs.attached = false
                vs.ourDeepSleepApplied = false
                vs.ourMaxFpsApplied = false
                vs.maxFpsGeneration++
                vs.deepSleepGeneration++
            }
        }
        executeActions(actions)
        onViewReleased?.let { cb ->
            HostThreadGuard.run("host.chronos.idle.on_released") { cb() }
        }
    }

    fun onHostSetMaximumFrameRate(view: Any, fps: Float) {
        if (isInternalMaxFpsCall()) return
        synchronized(lock) {
            val vs = getOrCreateViewLocked(view, coordinator = null)
            vs.hasHostMaxFps = true
            vs.hostMaxFps = fps
            vs.ourMaxFpsApplied = false
            vs.maxFpsGeneration++
        }
    }

    fun onHostCoordinatorSetVisibility(coordinator: Any, visible: Boolean) {
        if (isInternalVisibilityCall()) return
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val view = coordinatorToView[coordinator]?.get()
            val vs = if (view != null) views[view] else null
            if (vs != null) {
                vs.hostVisible = visible
                vs.ourDeepSleepApplied = false
                vs.deepSleepGeneration++
                if (!visible) {
                    cancelPendingEvalLocked(vs, actions)
                } else {
                    vs.wakeUntilMs = maxOf(vs.wakeUntilMs, nowMs() + ATTACH_SETTLE_MS)
                    evaluateViewLocked(vs, nowMs(), actions)
                }
            }
        }
        executeActions(actions)
    }

    fun onCoordinatorSurfaceChanged(coordinator: Any) {
        wakeByCoordinator(coordinator, SURFACE_WAKE_MS, wakeDeepSleep = false)
    }

    fun onCoordinatorSurfaceDestroyedOrReleased(coordinator: Any) {
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val view = coordinatorToView[coordinator]?.get()
            val vs = if (view != null) views[view] else null
            if (vs != null) {
                cancelPendingEvalLocked(vs, actions)
                vs.ourDeepSleepApplied = false
                vs.deepSleepGeneration++
            }
        }
        executeActions(actions)
    }

    fun onChronosUserInput(
        view: Any,
        durationMs: Long = INTERACTION_WAKE_MS,
        wakeDeepSleep: Boolean = true
    ) {
        wakeByView(view, durationMs, wakeDeepSleep = wakeDeepSleep)
    }

    fun onCoordinatorUserInput(
        coordinator: Any,
        durationMs: Long = INTERACTION_WAKE_MS,
        wakeDeepSleep: Boolean = true
    ) {
        wakeByCoordinator(coordinator, durationMs, wakeDeepSleep = wakeDeepSleep)
    }

    fun onRemoteHandlerBindChronosView(
        handler: Any,
        view: Any,
        coordinator: Any?,
        initialFullScreen: Boolean = false
    ) {
        markObserved()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = getOrCreateSessionLocked(handler)
            val vs = getOrCreateViewLocked(view, coordinator)
            vs.pendingSession?.let { pending ->
                session.mergeFromPending(pending)
                vs.pendingSession = null
            }
            session.viewRef = WeakReference(view)
            vs.sessionRef = WeakReference(session)
            if (!session.fullScreenExplicit) {
                session.isFullScreen = initialFullScreen
            }
            vs.wakeUntilMs = maxOf(vs.wakeUntilMs, nowMs() + ATTACH_SETTLE_MS)
            evaluateViewLocked(vs, nowMs(), actions)
        }
        executeActions(actions)
    }

    fun onPlayerClockChanged(handler: Any, rate: Float) {
        markObserved()
        val playing = rate.isFinite() && rate > PLAYING_RATE_EPSILON
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = getOrCreateSessionLocked(handler)
            val vs = session.viewRef?.get()?.let { views[it] }
            applyClockChangeLocked(session, vs, playing, now, actions)
        }
        executeActions(actions)
    }

    fun onPlayerClockChangedForView(view: Any, rate: Float) {
        markObserved()
        val playing = rate.isFinite() && rate > PLAYING_RATE_EPSILON
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val vs = getOrCreateViewLocked(view, coordinator = null)
            val session = getOrCreateViewSessionLocked(vs)
            applyClockChangeLocked(session, vs, playing, now, actions)
        }
        executeActions(actions)
    }

    private fun applyClockChangeLocked(
        session: SessionState,
        vs: ViewState?,
        playing: Boolean,
        now: Long,
        actions: MutableList<Action>
    ) {
        val wasPlaying = session.isPlaying
        session.clockKnown = true
        session.isPlaying = playing
        if (!playing) {
            if (wasPlaying || session.pausedSinceMs == 0L) {
                session.pausedSinceMs = now
            }
        } else {
            session.pausedSinceMs = 0L
        }
        if (vs != null) {
            evaluateViewLocked(vs, now, actions)
        }
    }

    fun onDanmakuVisibilityChanged(handler: Any, visible: Boolean) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = getOrCreateSessionLocked(handler)
            val vs = session.viewRef?.get()?.let { views[it] }
            applyDanmakuVisibilityLocked(session, vs, visible, now, actions)
        }
        executeActions(actions)
    }

    fun onSceneAndBizChanged(handler: Any, allowed: Boolean) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = getOrCreateSessionLocked(handler)
            val wasAllowed = session.sceneBizAllowed
            session.sceneBizAllowed = allowed
            if (allowed && !wasAllowed && !session.danmakuVisible) {
                session.danmakuOffSinceMs = now
            }
            val vs = session.viewRef?.get()?.let { views[it] }
            if (vs != null) {
                if (wasAllowed != allowed && !vs.ourDeepSleepApplied) {
                    vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + STATE_CHANGE_WAKE_MS)
                }
                evaluateViewLocked(vs, now, actions)
            }
        }
        executeActions(actions)
    }

    fun onSubtitleStateChanged(handler: Any, active: Boolean) {
        updateOverlayBlocker(handler, active, { it.hasActiveSubtitle }) {
            it.subtitleKnown = true
            it.hasActiveSubtitle = active
        }
    }

    fun onEyesProtectionChanged(handler: Any, enabled: Boolean) {
        updateOverlayBlocker(handler, enabled, { it.eyesProtectionEnabled }) { it.eyesProtectionEnabled = enabled }
    }

    fun onForcedChapterGuideChanged(handler: Any, enabled: Boolean) {
        updateOverlayBlocker(handler, enabled, { it.forcedChapterGuide }) { it.forcedChapterGuide = enabled }
    }

    fun onAudioOnlyModeChanged(handler: Any, audioOnly: Boolean) {
        updateOverlayBlocker(handler, audioOnly, { it.audioOnlyMode }) { it.audioOnlyMode = audioOnly }
    }

    fun onOnlineInfoChanged(handler: Any, enabled: Boolean) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = getOrCreateSessionLocked(handler)
            val changed = session.onlineInfoEnabled != enabled
            session.onlineInfoEnabled = enabled
            val vs = session.viewRef?.get()?.let { views[it] }
            if (vs != null) {
                if (changed && session.isFullScreen) {
                    vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + STATE_CHANGE_WAKE_MS)
                }
                evaluateViewLocked(vs, now, actions)
            }
        }
        executeActions(actions)
    }

    fun onFullScreenChangedForView(view: Any, fullScreen: Boolean) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val vs = getOrCreateViewLocked(view, coordinator = null)
            val session = getOrCreateViewSessionLocked(vs)
            val changed = !session.fullScreenExplicit || session.isFullScreen != fullScreen
            session.fullScreenExplicit = true
            session.isFullScreen = fullScreen
            if (changed) {
                if (!vs.ourDeepSleepApplied || (fullScreen && session.onlineInfoEnabled)) {
                    vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + STATE_CHANGE_WAKE_MS)
                }
                if (!fullScreen && !session.danmakuVisible) {
                    session.danmakuOffSinceMs = now
                }
            }
            evaluateViewLocked(vs, now, actions)
        }
        executeActions(actions)
    }

    fun onDanmakuVisibilityChangedForView(view: Any, visible: Boolean) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val vs = getOrCreateViewLocked(view, coordinator = null)
            val session = getOrCreateViewSessionLocked(vs)
            applyDanmakuVisibilityLocked(session, vs, visible, now, actions)
        }
        executeActions(actions)
    }

    private fun applyDanmakuVisibilityLocked(
        session: SessionState,
        vs: ViewState?,
        visible: Boolean,
        now: Long,
        actions: MutableList<Action>
    ) {
        val wasKnown = session.danmakuStateKnown
        val wasVisible = session.danmakuVisible
        session.danmakuStateKnown = true
        session.danmakuVisible = visible
        if (!visible) {
            if (wasVisible || !wasKnown || session.danmakuOffSinceMs == 0L) {
                session.danmakuOffSinceMs = now
            }
        } else {
            session.danmakuOffSinceMs = 0L
        }
        if (vs != null) {
            // 无论开弹幕还是关弹幕（含暂停态下存在字幕/全屏人数等无法进入 DEEP_SLEEP 的场景），
            // 均需立即唤醒渲染清屏或重新绘制，仅对已处于 DEEP_SLEEP 的重复 OFF 通知跳过唤醒。
            val redundantOffInDeepSleep = !visible && wasKnown && !wasVisible && vs.ourDeepSleepApplied
            if (!redundantOffInDeepSleep) {
                val wakeMs = if (visible) INTERACTION_WAKE_MS else STATE_CHANGE_WAKE_MS
                vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + wakeMs)
            }
            evaluateViewLocked(vs, now, actions)
        }
    }

    fun onSubtitleStateChangedForView(view: Any, active: Boolean) {
        updateOverlayBlockerForView(view, active, { it.hasActiveSubtitle }) {
            it.subtitleKnown = true
            it.hasActiveSubtitle = active
        }
    }

    fun onEyesProtectionChangedForView(view: Any, enabled: Boolean) {
        updateOverlayBlockerForView(view, enabled, { it.eyesProtectionEnabled }) { it.eyesProtectionEnabled = enabled }
    }

    fun onForcedChapterGuideChangedForView(view: Any, enabled: Boolean) {
        updateOverlayBlockerForView(view, enabled, { it.forcedChapterGuide }) { it.forcedChapterGuide = enabled }
    }

    fun onPugvInfoChanged(handler: Any, active: Boolean) {
        updateOverlayBlocker(handler, active, { it.pugvActive }) { it.pugvActive = active }
    }

    fun onViewProgressChanged(handler: Any, hasNonDanmakuOverlay: Boolean) {
        updateOverlayBlocker(handler, hasNonDanmakuOverlay, { it.hasNonDanmakuViewProgress }) {
            it.hasNonDanmakuViewProgress = hasNonDanmakuOverlay
        }
    }

    fun onInteractiveOverlayDetected(handler: Any) {
        updateOverlayBlocker(handler, true, { it.hasInteractiveOverlay }) { it.hasInteractiveOverlay = true }
    }

    fun onAudioOnlyModeChangedForView(view: Any, audioOnly: Boolean) {
        updateOverlayBlockerForView(view, audioOnly, { it.audioOnlyMode }) { it.audioOnlyMode = audioOnly }
    }

    fun onInteractiveOverlayDetectedForView(view: Any) {
        updateOverlayBlockerForView(view, true, { it.hasInteractiveOverlay }) { it.hasInteractiveOverlay = true }
    }

    fun onWorkChanged(handler: Any) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = getOrCreateSessionLocked(handler)
            session.resetPerVideoOverlays()
            // 清除上一集残留的播完暂停态，等待新视频真实播放速率上报后再判定是否暂停节流
            session.clockKnown = false
            session.isPlaying = true
            session.pausedSinceMs = 0L
            if (!session.danmakuVisible) {
                session.danmakuOffSinceMs = now
            }
            val vs = session.viewRef?.get()?.let { views[it] }
            if (vs != null) {
                vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + WORK_CHANGE_WAKE_MS)
                evaluateViewLocked(vs, now, actions)
            }
        }
        executeActions(actions)
    }

    /**
     * 瞬态活动唤醒：
     * - [wakeDeepSleep] 为 true 时（发弹幕、字幕样式刷新、用户交互）同步唤醒 `DEEP_SLEEP`；
     * - 为 false 时（常规 viewport 更新等）仅唤醒暂停降频态。
     */
    fun onTransientActivity(
        handler: Any,
        durationMs: Long = INTERACTION_WAKE_MS,
        wakeDeepSleep: Boolean = false
    ) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = sessions[handler] ?: return
            val vs = session.viewRef?.get()?.let { views[it] } ?: return
            if (!wakeDeepSleep && vs.ourDeepSleepApplied) return
            vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + durationMs)
            evaluateViewLocked(vs, now, actions)
        }
        executeActions(actions)
    }

    fun onTransientActivityForView(
        view: Any,
        durationMs: Long = INTERACTION_WAKE_MS,
        wakeDeepSleep: Boolean = false
    ) {
        wakeByView(view, durationMs, wakeDeepSleep = wakeDeepSleep)
    }

    fun onSubtitleStyleRefreshed(handler: Any) {
        onTransientActivity(handler, durationMs = INTERACTION_WAKE_MS, wakeDeepSleep = true)
    }

    fun onRemoteHandlerStopped(handler: Any) {
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = sessions[handler] ?: return
            val vs = session.viewRef?.get()?.let { views[it] }
            if (vs != null) {
                cancelPendingEvalLocked(vs, actions)
                if (vs.ourDeepSleepApplied) {
                    vs.ourDeepSleepApplied = false
                    val gen = ++vs.deepSleepGeneration
                    val coordRef = vs.coordinatorRef
                    if (coordRef != null && coordRef.get() != null && vs.hostVisible) {
                        actions.add(Action.SetCoordinatorVisible(vs.viewRef, coordRef, true, gen))
                    }
                } else {
                    vs.deepSleepGeneration++
                }
                if (vs.ourMaxFpsApplied) {
                    vs.ourMaxFpsApplied = false
                    val gen = ++vs.maxFpsGeneration
                    if (vs.viewRef.get() != null) {
                        actions.add(Action.SetMaxFps(vs.viewRef, vs.hostMaxFps, gen))
                    }
                } else {
                    vs.maxFpsGeneration++
                }
            }
        }
        executeActions(actions)
    }

    internal fun isViewPausedThrottledForTest(view: Any): Boolean =
        synchronized(lock) { views[view]?.ourMaxFpsApplied == true }

    internal fun isViewDeepSleptForTest(view: Any): Boolean =
        synchronized(lock) { views[view]?.ourDeepSleepApplied == true }

    internal fun recordedHostMaxFpsForTest(view: Any): Float? =
        synchronized(lock) { views[view]?.takeIf { it.hasHostMaxFps }?.hostMaxFps }

    private fun markObserved() {
        if (reportedObserved.compareAndSet(false, true)) {
            onFirstObserved?.let { cb ->
                HostThreadGuard.run("host.chronos.idle.observed") { cb() }
            }
        }
    }

    private inline fun updateOverlayBlocker(
        handler: Any,
        active: Boolean,
        reader: (SessionState) -> Boolean,
        mutator: (SessionState) -> Unit
    ) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = getOrCreateSessionLocked(handler)
            val prev = reader(session)
            mutator(session)
            val vs = session.viewRef?.get()?.let { views[it] }
            if (vs != null) {
                if (active || prev != active) {
                    val wakeMs = if (active) INTERACTION_WAKE_MS else STATE_CHANGE_WAKE_MS
                    vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + wakeMs)
                }
                evaluateViewLocked(vs, now, actions)
            }
        }
        executeActions(actions)
    }

    private inline fun updateOverlayBlockerForView(
        view: Any,
        active: Boolean,
        reader: (SessionState) -> Boolean,
        mutator: (SessionState) -> Unit
    ) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val vs = getOrCreateViewLocked(view, coordinator = null)
            val session = getOrCreateViewSessionLocked(vs)
            val prev = reader(session)
            mutator(session)
            if (active || prev != active) {
                val wakeMs = if (active) INTERACTION_WAKE_MS else STATE_CHANGE_WAKE_MS
                vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + wakeMs)
            }
            evaluateViewLocked(vs, now, actions)
        }
        executeActions(actions)
    }

    private fun wakeByCoordinator(coordinator: Any, durationMs: Long, wakeDeepSleep: Boolean) {
        val view = synchronized(lock) { coordinatorToView[coordinator]?.get() } ?: return
        wakeByView(view, durationMs, wakeDeepSleep)
    }

    private fun wakeByView(view: Any, durationMs: Long, wakeDeepSleep: Boolean) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val vs = views[view] ?: return
            if (!wakeDeepSleep && vs.ourDeepSleepApplied) return
            vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + durationMs)
            evaluateViewLocked(vs, now, actions)
        }
        executeActions(actions)
    }

    private fun getOrCreateViewLocked(view: Any, coordinator: Any?): ViewState {
        val existing = views[view]
        if (existing != null) {
            if (coordinator != null) {
                existing.coordinatorRef = WeakReference(coordinator)
                coordinatorToView[coordinator] = WeakReference(view)
            }
            return existing
        }
        val created = ViewState(view, coordinator)
        views[view] = created
        if (coordinator != null) {
            coordinatorToView[coordinator] = WeakReference(view)
        }
        return created
    }

    private fun getOrCreateSessionLocked(handler: Any): SessionState =
        sessions.getOrPut(handler) { SessionState() }

    private fun getOrCreateViewSessionLocked(vs: ViewState): SessionState {
        vs.sessionRef?.get()?.let { return it }
        return vs.pendingSession ?: SessionState().also { vs.pendingSession = it }
    }

    private fun evaluateViewLocked(vs: ViewState, now: Long, actions: MutableList<Action>) {
        cancelPendingEvalLocked(vs, actions)
        val view = vs.viewRef.get()
        if (view == null || !vs.attached || !vs.hostVisible) {
            return
        }
        val session = vs.sessionRef?.get()
        if (session == null) {
            restoreActiveStateLocked(vs, view, actions)
            return
        }

        // 判定 1：仅在深休眠保护链完备且开启时，白名单点播关弹幕无任何非弹幕覆盖层 -> 引擎级 DEEP_SLEEP
        val deepSleepEligible = deepSleepEnabled &&
            session.sceneBizAllowed &&
            session.danmakuStateKnown &&
            !session.danmakuVisible &&
            !session.hasAnyNonDanmakuOverlay()

        if (deepSleepEligible) {
            val readyAt = maxOf(vs.wakeUntilMs, session.danmakuOffSinceMs + DANMAKU_OFF_SETTLE_MS)
            if (now >= readyAt) {
                val coordRef = vs.coordinatorRef
                if (coordRef != null && coordRef.get() != null) {
                    if (vs.ourMaxFpsApplied) {
                        vs.ourMaxFpsApplied = false
                        val fpsGen = ++vs.maxFpsGeneration
                        actions.add(Action.SetMaxFps(vs.viewRef, vs.hostMaxFps, fpsGen))
                    }
                    if (!vs.ourDeepSleepApplied) {
                        vs.ourDeepSleepApplied = true
                        val visGen = ++vs.deepSleepGeneration
                        actions.add(Action.SetCoordinatorVisible(vs.viewRef, coordRef, false, visGen))
                    }
                    return
                }
            } else {
                if (vs.ourDeepSleepApplied) {
                    vs.ourDeepSleepApplied = false
                    val visGen = ++vs.deepSleepGeneration
                    vs.coordinatorRef?.takeIf { it.get() != null }?.let { coordRef ->
                        actions.add(Action.SetCoordinatorVisible(vs.viewRef, coordRef, true, visGen))
                    }
                }
                if (vs.ourMaxFpsApplied) {
                    vs.ourMaxFpsApplied = false
                    val fpsGen = ++vs.maxFpsGeneration
                    actions.add(Action.SetMaxFps(vs.viewRef, vs.hostMaxFps, fpsGen))
                }
                scheduleEvalLocked(vs, readyAt - now, actions)
                return
            }
        }

        // 若此前处于 DEEP_SLEEP 但已不再满足条件，立即按代次唤醒 ViewCoordinator
        if (vs.ourDeepSleepApplied) {
            vs.ourDeepSleepApplied = false
            val visGen = ++vs.deepSleepGeneration
            vs.coordinatorRef?.takeIf { it.get() != null }?.let { coordRef ->
                actions.add(Action.SetCoordinatorVisible(vs.viewRef, coordRef, true, visGen))
            }
        }

        // 判定 2：视频暂停或播完静止（保留画面静止弹幕与字幕，仅单实例降帧，不触碰 ViewCoordinator 可见性）
        if (session.clockKnown && !session.isPlaying) {
            val readyAt = maxOf(vs.wakeUntilMs, session.pausedSinceMs + PAUSE_SETTLE_MS)
            if (now >= readyAt) {
                if (!vs.ourMaxFpsApplied) {
                    vs.ourMaxFpsApplied = true
                    val fpsGen = ++vs.maxFpsGeneration
                    actions.add(Action.SetMaxFps(vs.viewRef, PAUSED_FALLBACK_MAX_FPS, fpsGen))
                }
                return
            }
            if (vs.ourMaxFpsApplied) {
                vs.ourMaxFpsApplied = false
                val fpsGen = ++vs.maxFpsGeneration
                actions.add(Action.SetMaxFps(vs.viewRef, vs.hostMaxFps, fpsGen))
            }
            scheduleEvalLocked(vs, readyAt - now, actions)
            return
        }

        // 判定 3：正常播放且需要渲染
        if (vs.ourMaxFpsApplied) {
            vs.ourMaxFpsApplied = false
            val fpsGen = ++vs.maxFpsGeneration
            actions.add(Action.SetMaxFps(vs.viewRef, vs.hostMaxFps, fpsGen))
        }
    }

    private fun restoreActiveStateLocked(vs: ViewState, view: Any, actions: MutableList<Action>) {
        if (vs.ourDeepSleepApplied) {
            vs.ourDeepSleepApplied = false
            val visGen = ++vs.deepSleepGeneration
            vs.coordinatorRef?.takeIf { it.get() != null }?.let { coordRef ->
                actions.add(Action.SetCoordinatorVisible(vs.viewRef, coordRef, true, visGen))
            }
        }
        if (vs.ourMaxFpsApplied) {
            vs.ourMaxFpsApplied = false
            val fpsGen = ++vs.maxFpsGeneration
            if (view === vs.viewRef.get()) {
                actions.add(Action.SetMaxFps(vs.viewRef, vs.hostMaxFps, fpsGen))
            }
        }
    }

    private fun scheduleEvalLocked(vs: ViewState, delayMs: Long, actions: MutableList<Action>) {
        val evalGen = ++vs.evalGeneration
        actions.add(Action.ScheduleEval(delayMs.coerceAtLeast(1L), vs.viewRef, evalGen))
    }

    private fun cancelPendingEvalLocked(vs: ViewState, actions: MutableList<Action>) {
        vs.evalGeneration++
        val pending = vs.pendingEvalTask ?: return
        vs.pendingEvalTask = null
        actions.add(Action.CancelEval(pending))
    }

    private fun executeActions(actions: List<Action>) {
        if (actions.isEmpty()) return
        for (i in 0 until actions.size) {
            when (val action = actions[i]) {
                is Action.CancelEval -> cancelOnMain(action.task)
                is Action.ScheduleEval -> {
                    val viewRef = action.viewRef
                    val evalGen = action.evalGeneration
                    val task = scheduleOnMain(action.delayMs) {
                        val followUp = ArrayList<Action>(4)
                        synchronized(lock) {
                            val targetView = viewRef.get() ?: return@synchronized
                            val cur = views[targetView] ?: return@synchronized
                            if (cur.evalGeneration != evalGen) return@synchronized
                            cur.pendingEvalTask = null
                            evaluateViewLocked(cur, nowMs(), followUp)
                        }
                        executeActions(followUp)
                    }
                    var cancelImmediately = false
                    synchronized(lock) {
                        val targetView = viewRef.get()
                        val cur = if (targetView != null) views[targetView] else null
                        if (cur != null && cur.evalGeneration == evalGen) {
                            cur.pendingEvalTask = task
                        } else {
                            cancelImmediately = true
                        }
                    }
                    if (cancelImmediately) {
                        cancelOnMain(task)
                    }
                }
                is Action.SetMaxFps -> {
                    runOnMain {
                        val targetView = action.viewRef.get() ?: return@runOnMain
                        val valid = synchronized(lock) {
                            val cur = views[targetView]
                            cur != null && cur.maxFpsGeneration == action.generation
                        }
                        if (!valid) return@runOnMain
                        internalMaxFpsActive.incrementAndGet()
                        internalMaxFpsGuard.set(true)
                        try {
                            applyMaxFps(targetView, action.fps)
                        } finally {
                            internalMaxFpsGuard.remove()
                            internalMaxFpsActive.decrementAndGet()
                        }
                        if (action.fps > 0f && action.fps <= PAUSED_FALLBACK_MAX_FPS &&
                            reportedPausedThrottle.compareAndSet(false, true)
                        ) {
                            onFirstPausedThrottle?.let { cb ->
                                HostThreadGuard.run("host.chronos.idle.first_pause") { cb() }
                            }
                        }
                    }
                }
                is Action.SetCoordinatorVisible -> {
                    runOnMain {
                        val targetCoord = action.coordinatorRef.get() ?: return@runOnMain
                        val valid = synchronized(lock) {
                            val v = action.viewRef.get() ?: return@synchronized false
                            val cur = views[v]
                            cur != null && cur.deepSleepGeneration == action.generation
                        }
                        if (!valid) return@runOnMain
                        internalVisibilityActive.incrementAndGet()
                        internalVisibilityGuard.set(true)
                        try {
                            applyCoordinatorVisibility(targetCoord, action.visible)
                        } finally {
                            internalVisibilityGuard.remove()
                            internalVisibilityActive.decrementAndGet()
                        }
                        if (!action.visible && reportedDeepSleep.compareAndSet(false, true)) {
                            onFirstDeepSleep?.let { cb ->
                                HostThreadGuard.run("host.chronos.idle.first_sleep") { cb() }
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        internal const val PAUSE_SETTLE_MS = 1500L
        internal const val DANMAKU_OFF_SETTLE_MS = 1500L
        internal const val INTERACTION_WAKE_MS = 2000L
        internal const val GESTURE_HANDLED_WAKE_MS = 6500L
        internal const val STATE_CHANGE_WAKE_MS = 1500L
        internal const val SURFACE_WAKE_MS = 600L
        internal const val ATTACH_SETTLE_MS = 400L
        internal const val WORK_CHANGE_WAKE_MS = 1500L

        /**
         * 暂停态低频保底帧率：libchronos `Animator::OnVsync` 会将距上次渲染帧的真实耗时 `dt`
         * 直接传给 JS `cron.Action`（如弹幕点选 `PREPROCESS_TIMEOUT = 0.8s`、弹窗进出场动画 `0.25s`）。
         * 维持 `2.0f`（单帧上限 500ms < 800ms）既可削减 96.7% 暂停空转帧，又避免唤醒首帧 `dt`
         * 越过 `PREPROCESS_TIMEOUT` 导致点选取消或跳过弹窗动画。
         */
        internal const val PAUSED_FALLBACK_MAX_FPS = 2.0f
        private const val PLAYING_RATE_EPSILON = 0.001f

        // 仅白名单确定走新版 ViewProgressDetail 且无复杂直播/旧版详情覆盖层的点播场景
        internal val SAFE_DEEP_SLEEP_SCENES = setOf(
            "SCENE_DETAIL",
            "SCENE_OFFLINE",
            "SCENE_VIDEO_PLAYLIST"
        )

        // 保守白名单：仅 UGC 点播，排除直播、PUGV 及高复杂度 OGV 番剧覆盖层（ASS/跳过/彩蛋）
        internal val SAFE_DEEP_SLEEP_BIZES = setOf(
            "BIZ_UGC"
        )

        private val INTERACTIVE_OVERLAY_TOKENS = arrayOf(
            "InteractiveVideo",
            "OperationCard",
            "AdDanmaku",
            "CommandDm",
            "CommandDanmaku",
            "Vote",
            "Grade",
            "Reserve",
            "ClockIn",
            "HighEnergy",
            "HotSpot",
            "ContractCard",
            "AiSummary",
            "AiInsight",
            "Skip",
            "Clip"
        )

        private val USER_INTERACTION_MESSAGE_TOKENS = arrayOf(
            "TouchEventReceive",
            "GestureEventReceived",
            "InteractiveTouchEvent",
            "PlayerControlBarChange",
            "DanmakuFilterChange",
            "PreferenceChange",
            "VideoSeeking",
            "VideoSpeeding",
            "DanmakuSent",
            "DanmakuLike",
            "DanmakuDelete",
            "DanmakuRecall"
        )

        internal fun isSafeSceneAndBizName(sceneName: String?, bizName: String?): Boolean =
            sceneName in SAFE_DEEP_SLEEP_SCENES && bizName in SAFE_DEEP_SLEEP_BIZES

        internal fun isInteractiveOverlayMessageClassName(className: String?): Boolean {
            if (className.isNullOrEmpty()) return false
            for (token in INTERACTIVE_OVERLAY_TOKENS) {
                if (className.contains(token, ignoreCase = true)) return true
            }
            return false
        }

        internal fun isUserInteractionMessageClassName(className: String?): Boolean {
            if (className.isNullOrEmpty()) return false
            for (token in USER_INTERACTION_MESSAGE_TOKENS) {
                if (className.contains(token, ignoreCase = true)) return true
            }
            return false
        }

        /**
         * 对齐宿主 JS `DanmakuSwitch.applySwitchState(enabled, switch_state)`：
         * 三态开关 `switch_state`（1=开、2=精简、3=关）优先级高于旧二态 `enabled`。
         */
        internal fun resolveDanmakuVisibleFromSwitch(enabled: Boolean?, switchState: Int?): Boolean? =
            if (switchState != null && switchState in 1..3) {
                switchState != 3
            } else {
                enabled
            }

        internal fun isActiveSubtitleLanguage(language: String?): Boolean {
            if (language.isNullOrBlank()) return false
            return !language.equals("NULL", ignoreCase = true)
        }
    }
}

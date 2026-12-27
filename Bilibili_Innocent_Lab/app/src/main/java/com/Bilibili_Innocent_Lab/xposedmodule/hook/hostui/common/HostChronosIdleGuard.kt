// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * 治理宿主 Chronos（弹幕/字幕/互动覆盖层引擎）在静止态与无可见内容态的高频空转（零视觉与功能损失）：
 *
 * 实机剖析发现两类高频宿主空转：
 * 1. 视频暂停或播完停在重播页（`playbackRate <= 0`）：JS 侧 `dmDriver` 与 `danmakuDisplayer` 已停滞，
 *    但原生 `ViewCoordinator` 仍以 60Hz 通过 `VsyncWaiter.asyncWaitForVsync` 唤醒 `CRON.Main`
 *    执行完整场景遍历与内存分配（占整进程约 14%–18% CPU）。
 *    - 不能调用 `ViewCoordinator.setVisibility(false)`，否则 JS `onRunningStateChanged(false)` 会清空
 *      屏幕上的静止弹幕与字幕。
 *    - 正确做法：在 `playbackRate <= 0` 稳定 500ms 后将实例 `maximumFrameRate` 降至低保底值，
 *      且当进程内全部可见 `ChronosView` 均已处于暂停空转态时，在 `VsyncWaiter.asyncWaitForVsync`
 *      挂起 `cookie` 实现 0Hz 休眠；一旦用户点击/拖动/切进度/改设置/发弹幕/继续播放/卸载视图，
 *      立即释放挂起的 `cookie` 并恢复原始帧率，静止弹幕与字幕完整保留、交互零延迟。
 * 2. 点播视频播放中关闭弹幕（`DanmakuState.OFF`）且确认无字幕、无护眼、无听视频、无章节引导/关注卡、
 *    无互动视频、无在线人数/PUGV 等非弹幕覆盖层：
 *    宿主默认仅将弹幕根节点 `hidden = true`，`CRON.Main`（60Hz）、`CRON.DFM_WORKER`（持续排版光栅化）
 *    和 `CRON.MASK_WORKE`（持续解码防挡蒙版）仍在全速空跑（合计占整进程约 31.6% CPU）。
 *    - 正确做法：仅在白名单点播场景确认上述所有非弹幕覆盖层均未激活且稳定 1000ms 后，
 *      对 `ViewCoordinator` 施加 `setVisibility(false)` 触发引擎原生暂停（三线程一并停转）；
 *      用户重新打开弹幕、开启字幕、切换视频或出现任何非弹幕覆盖层时在事件前立即恢复 `setVisibility(true)`，
 *      宿主 JS `onRunningStateChanged(true)` 会自动 `dmDriver.seekTo` 精准同步到当前播放进度。
 */
internal class HostChronosIdleGuard(
    private val nowMs: () -> Long = { SystemClock.uptimeMillis() },
    private val scheduleOnMain: (Long, Runnable) -> Unit = DefaultMainScheduler::postDelayed,
    private val cancelOnMain: (Runnable) -> Unit = DefaultMainScheduler::removeCallbacks,
    private val runOnMain: (Runnable) -> Unit = DefaultMainScheduler::runOrPost,
    private val applyMaxFps: (chronosView: Any, fps: Float) -> Unit,
    private val applyCoordinatorVisibility: (coordinator: Any, visible: Boolean) -> Unit,
    private val deliverVsyncCookie: (cookie: Long) -> Unit,
    private val onFirstPausedThrottle: (() -> Unit)? = null,
    private val onFirstDeepSleep: (() -> Unit)? = null
) {
    private object DefaultMainScheduler {
        private val mainHandler = Handler(Looper.getMainLooper())

        fun postDelayed(delayMs: Long, runnable: Runnable) {
            if (delayMs <= 0L) {
                mainHandler.post(runnable)
            } else {
                mainHandler.postDelayed(runnable, delayMs)
            }
        }

        fun removeCallbacks(runnable: Runnable) {
            mainHandler.removeCallbacks(runnable)
        }

        fun runOrPost(runnable: Runnable) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                runnable.run()
            } else {
                mainHandler.post(runnable)
            }
        }
    }

    private sealed class Action {
        class SetMaxFps(val view: Any, val fps: Float) : Action()
        class SetCoordinatorVisible(val coordinator: Any, val visible: Boolean) : Action()
        class DeliverVsync(val cookie: Long) : Action()
        class ScheduleEval(val delayMs: Long, val task: Runnable) : Action()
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
        var hostMaxFps: Float = 0f
        var ourMaxFpsApplied: Boolean = false
        var ourDeepSleepApplied: Boolean = false
        var vsyncPaused: Boolean = false
        var wakeUntilMs: Long = 0L
        var sessionRef: WeakReference<SessionState>? = null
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

        // 任一非弹幕覆盖层标志为 true 时严禁进入 DEEP_SLEEP（仍保留暂停/播完降频优化）
        // 注：宿主 JS `Eb.checkVisibility` 在竖屏半屏（!isFullScreen）下始终隐藏 onlineViewer，
        //     因此 onlineInfoEnabled 仅在全屏模式下阻断 DEEP_SLEEP。
        var hasActiveSubtitle: Boolean = false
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

        fun resetPerVideoOverlays() {
            hasActiveSubtitle = false
            forcedChapterGuide = false
            onlineInfoEnabled = false
            pugvActive = false
            hasNonDanmakuViewProgress = false
            hasInteractiveOverlay = false
        }
    }

    private val lock = Any()
    private val views = WeakHashMap<Any, ViewState>()
    private val coordinatorToView = WeakHashMap<Any, WeakReference<Any>>()
    private val sessions = WeakHashMap<Any, SessionState>()
    private val parkedCookies = ArrayList<Long>(4)

    private val internalMaxFpsGuard = ThreadLocal<Boolean>()
    private val internalVisibilityGuard = ThreadLocal<Boolean>()
    private val internalVsyncGuard = ThreadLocal<Boolean>()

    @Volatile private var reportedPausedThrottle = false
    @Volatile private var reportedDeepSleep = false

    fun isInternalMaxFpsCall(): Boolean = internalMaxFpsGuard.get() == true

    fun isInternalVisibilityCall(): Boolean = internalVisibilityGuard.get() == true

    fun isInternalVsyncCall(): Boolean = internalVsyncGuard.get() == true

    fun onChronosViewAttached(view: Any, coordinator: Any?) {
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val vs = getOrCreateViewLocked(view, coordinator)
            vs.attached = true
            vs.hostVisible = true
            vs.ourDeepSleepApplied = false
            vs.wakeUntilMs = maxOf(vs.wakeUntilMs, nowMs() + ATTACH_SETTLE_MS)
            evaluateViewLocked(vs, nowMs(), actions)
            syncGlobalVsyncLocked(actions)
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
                vs.vsyncPaused = false
                vs.ourDeepSleepApplied = false
                if (vs.ourMaxFpsApplied) {
                    vs.ourMaxFpsApplied = false
                    actions.add(Action.SetMaxFps(view, vs.hostMaxFps))
                }
            }
            drainParkedCookiesLocked(actions)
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
                vs.vsyncPaused = false
                vs.ourDeepSleepApplied = false
            }
            drainParkedCookiesLocked(actions)
        }
        executeActions(actions)
    }

    fun onHostSetMaximumFrameRate(view: Any, fps: Float) {
        if (isInternalMaxFpsCall()) return
        synchronized(lock) {
            val vs = views[view] ?: return
            vs.hostMaxFps = fps
            vs.ourMaxFpsApplied = false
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
                if (!visible) {
                    vs.vsyncPaused = false
                    cancelPendingEvalLocked(vs, actions)
                } else {
                    vs.wakeUntilMs = maxOf(vs.wakeUntilMs, nowMs() + ATTACH_SETTLE_MS)
                    evaluateViewLocked(vs, nowMs(), actions)
                }
            }
            if (!visible) {
                drainParkedCookiesLocked(actions)
            } else {
                syncGlobalVsyncLocked(actions)
            }
        }
        executeActions(actions)
    }

    fun onCoordinatorSurfaceChanged(coordinator: Any) {
        wakeByCoordinator(coordinator, SURFACE_WAKE_MS)
    }

    fun onCoordinatorSurfaceDestroyedOrReleased(coordinator: Any) {
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val view = coordinatorToView[coordinator]?.get()
            val vs = if (view != null) views[view] else null
            if (vs != null) {
                cancelPendingEvalLocked(vs, actions)
                vs.vsyncPaused = false
                vs.ourDeepSleepApplied = false
            }
            drainParkedCookiesLocked(actions)
        }
        executeActions(actions)
    }

    fun onChronosUserInput(view: Any) {
        wakeByView(view, INTERACTION_WAKE_MS)
    }

    fun onCoordinatorUserInput(coordinator: Any) {
        wakeByCoordinator(coordinator, INTERACTION_WAKE_MS)
    }

    /**
     * 在 `VsyncWaiter.asyncWaitForVsync(cookie)` 入口判定是否可将该帧挂起（0Hz 休眠）。
     * 返回 true 表示本次 VSync 已由本类安全接管并挂起，调用方应跳过原生 `Choreographer` 注册。
     */
    fun shouldParkVsync(cookie: Long): Boolean {
        if (isInternalVsyncCall()) return false
        var firstPause = false
        val parked = synchronized(lock) {
            if (!canParkGlobalVsyncLocked()) return@synchronized false
            if (parkedCookies.size >= MAX_PARKED_COOKIES) return@synchronized false
            parkedCookies.add(cookie)
            if (!reportedPausedThrottle) {
                reportedPausedThrottle = true
                firstPause = true
            }
            true
        }
        if (firstPause) {
            onFirstPausedThrottle?.invoke()
        }
        return parked
    }

    fun onRemoteHandlerBindChronosView(
        handler: Any,
        view: Any,
        coordinator: Any?,
        initialFullScreen: Boolean = false
    ) {
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = getOrCreateSessionLocked(handler)
            val vs = getOrCreateViewLocked(view, coordinator)
            session.viewRef = WeakReference(view)
            vs.sessionRef = WeakReference(session)
            if (!session.fullScreenExplicit) {
                session.isFullScreen = initialFullScreen
            }
            vs.wakeUntilMs = maxOf(vs.wakeUntilMs, nowMs() + ATTACH_SETTLE_MS)
            evaluateViewLocked(vs, nowMs(), actions)
            syncGlobalVsyncLocked(actions)
        }
        executeActions(actions)
    }

    fun onPlayerClockChanged(handler: Any, rate: Float) {
        val playing = rate.isFinite() && rate > PLAYING_RATE_EPSILON
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = getOrCreateSessionLocked(handler)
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
            val vs = session.viewRef?.get()?.let { views[it] }
            if (vs != null) {
                evaluateViewLocked(vs, now, actions)
            }
            syncGlobalVsyncLocked(actions)
        }
        executeActions(actions)
    }

    fun onDanmakuVisibilityChanged(handler: Any, visible: Boolean) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = getOrCreateSessionLocked(handler)
            val wasVisible = session.danmakuVisible
            session.danmakuStateKnown = true
            session.danmakuVisible = visible
            if (!visible) {
                if (wasVisible || session.danmakuOffSinceMs == 0L) {
                    session.danmakuOffSinceMs = now
                }
            } else {
                session.danmakuOffSinceMs = 0L
            }
            val vs = session.viewRef?.get()?.let { views[it] }
            if (vs != null) {
                if (visible) {
                    vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + INTERACTION_WAKE_MS)
                }
                evaluateViewLocked(vs, now, actions)
            }
            syncGlobalVsyncLocked(actions)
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
                evaluateViewLocked(vs, now, actions)
            }
            syncGlobalVsyncLocked(actions)
        }
        executeActions(actions)
    }

    fun onSubtitleStateChanged(handler: Any, active: Boolean) {
        updateOverlayBlocker(handler, active) { it.hasActiveSubtitle = active }
    }

    fun onEyesProtectionChanged(handler: Any, enabled: Boolean) {
        updateOverlayBlocker(handler, enabled) { it.eyesProtectionEnabled = enabled }
    }

    fun onForcedChapterGuideChanged(handler: Any, enabled: Boolean) {
        updateOverlayBlocker(handler, enabled) { it.forcedChapterGuide = enabled }
    }

    fun onAudioOnlyModeChanged(handler: Any, audioOnly: Boolean) {
        updateOverlayBlocker(handler, audioOnly) { it.audioOnlyMode = audioOnly }
    }

    fun onOnlineInfoChanged(handler: Any, enabled: Boolean) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = getOrCreateSessionLocked(handler)
            session.onlineInfoEnabled = enabled
            val vs = session.viewRef?.get()?.let { views[it] }
            if (vs != null) {
                if (enabled && session.isFullScreen) {
                    vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + INTERACTION_WAKE_MS)
                }
                evaluateViewLocked(vs, now, actions)
            }
            syncGlobalVsyncLocked(actions)
        }
        executeActions(actions)
    }

    fun onFullScreenChangedForView(view: Any, fullScreen: Boolean) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val vs = views[view] ?: return
            val session = vs.sessionRef?.get() ?: return
            session.fullScreenExplicit = true
            session.isFullScreen = fullScreen
            if (fullScreen && session.onlineInfoEnabled) {
                vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + INTERACTION_WAKE_MS)
            } else if (!fullScreen && !session.danmakuVisible) {
                session.danmakuOffSinceMs = now
            }
            evaluateViewLocked(vs, now, actions)
            syncGlobalVsyncLocked(actions)
        }
        executeActions(actions)
    }

    fun onDanmakuVisibilityChangedForView(view: Any, visible: Boolean) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val vs = views[view] ?: return
            val session = vs.sessionRef?.get() ?: return
            val wasVisible = session.danmakuVisible
            session.danmakuStateKnown = true
            session.danmakuVisible = visible
            if (!visible) {
                if (wasVisible || session.danmakuOffSinceMs == 0L) {
                    session.danmakuOffSinceMs = now
                }
            } else {
                session.danmakuOffSinceMs = 0L
                vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + INTERACTION_WAKE_MS)
            }
            evaluateViewLocked(vs, now, actions)
            syncGlobalVsyncLocked(actions)
        }
        executeActions(actions)
    }

    fun onSubtitleStateChangedForView(view: Any, active: Boolean) {
        updateOverlayBlockerForView(view, active) { it.hasActiveSubtitle = active }
    }

    fun onEyesProtectionChangedForView(view: Any, enabled: Boolean) {
        updateOverlayBlockerForView(view, enabled) { it.eyesProtectionEnabled = enabled }
    }

    fun onForcedChapterGuideChangedForView(view: Any, enabled: Boolean) {
        updateOverlayBlockerForView(view, enabled) { it.forcedChapterGuide = enabled }
    }

    fun onPugvInfoChanged(handler: Any, active: Boolean) {
        updateOverlayBlocker(handler, active) { it.pugvActive = active }
    }

    fun onViewProgressChanged(handler: Any, hasNonDanmakuOverlay: Boolean) {
        updateOverlayBlocker(handler, hasNonDanmakuOverlay) {
            it.hasNonDanmakuViewProgress = hasNonDanmakuOverlay
        }
    }

    fun onInteractiveOverlayDetected(handler: Any) {
        updateOverlayBlocker(handler, true) { it.hasInteractiveOverlay = true }
    }

    fun onAudioOnlyModeChangedForView(view: Any, audioOnly: Boolean) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val vs = views[view] ?: return
            val session = vs.sessionRef?.get() ?: return
            session.audioOnlyMode = audioOnly
            if (audioOnly) {
                vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + INTERACTION_WAKE_MS)
            }
            evaluateViewLocked(vs, now, actions)
            syncGlobalVsyncLocked(actions)
        }
        executeActions(actions)
    }

    fun onInteractiveOverlayDetectedForView(view: Any) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val vs = views[view] ?: return
            val session = vs.sessionRef?.get() ?: return
            session.hasInteractiveOverlay = true
            vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + INTERACTION_WAKE_MS)
            evaluateViewLocked(vs, now, actions)
            syncGlobalVsyncLocked(actions)
        }
        executeActions(actions)
    }

    fun onWorkChanged(handler: Any) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = getOrCreateSessionLocked(handler)
            session.resetPerVideoOverlays()
            if (!session.danmakuVisible) {
                session.danmakuOffSinceMs = now
            }
            val vs = session.viewRef?.get()?.let { views[it] }
            if (vs != null) {
                vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + WORK_CHANGE_WAKE_MS)
                evaluateViewLocked(vs, now, actions)
            }
            syncGlobalVsyncLocked(actions)
        }
        executeActions(actions)
    }

    fun onTransientActivity(handler: Any, durationMs: Long = INTERACTION_WAKE_MS) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = sessions[handler] ?: return
            val vs = session.viewRef?.get()?.let { views[it] } ?: return
            vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + durationMs)
            // 仅在非 DEEP_SLEEP 时唤醒 VSync（例如暂停状态下拖拽进度条、发弹幕、改设置）
            if (!vs.ourDeepSleepApplied) {
                evaluateViewLocked(vs, now, actions)
                syncGlobalVsyncLocked(actions)
            }
        }
        executeActions(actions)
    }

    fun onRemoteHandlerStopped(handler: Any) {
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = sessions[handler] ?: return
            val vs = session.viewRef?.get()?.let { views[it] }
            if (vs != null) {
                cancelPendingEvalLocked(vs, actions)
                vs.vsyncPaused = false
                if (vs.ourDeepSleepApplied) {
                    vs.ourDeepSleepApplied = false
                    val coord = vs.coordinatorRef?.get()
                    if (coord != null && vs.hostVisible) {
                        actions.add(Action.SetCoordinatorVisible(coord, true))
                    }
                }
                if (vs.ourMaxFpsApplied) {
                    vs.ourMaxFpsApplied = false
                    vs.viewRef.get()?.let { actions.add(Action.SetMaxFps(it, vs.hostMaxFps)) }
                }
            }
            drainParkedCookiesLocked(actions)
        }
        executeActions(actions)
    }

    internal fun parkedCookieCountForTest(): Int = synchronized(lock) { parkedCookies.size }

    internal fun isViewVsyncPausedForTest(view: Any): Boolean = synchronized(lock) { views[view]?.vsyncPaused == true }

    internal fun isViewDeepSleptForTest(view: Any): Boolean =
        synchronized(lock) { views[view]?.ourDeepSleepApplied == true }

    private fun updateOverlayBlocker(handler: Any, active: Boolean, mutator: (SessionState) -> Unit) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val session = getOrCreateSessionLocked(handler)
            mutator(session)
            val vs = session.viewRef?.get()?.let { views[it] }
            if (vs != null) {
                if (active) {
                    vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + INTERACTION_WAKE_MS)
                }
                evaluateViewLocked(vs, now, actions)
            }
            syncGlobalVsyncLocked(actions)
        }
        executeActions(actions)
    }

    private fun updateOverlayBlockerForView(view: Any, active: Boolean, mutator: (SessionState) -> Unit) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val vs = views[view] ?: return
            val session = vs.sessionRef?.get() ?: return
            mutator(session)
            if (active) {
                vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + INTERACTION_WAKE_MS)
            }
            evaluateViewLocked(vs, now, actions)
            syncGlobalVsyncLocked(actions)
        }
        executeActions(actions)
    }

    private fun wakeByCoordinator(coordinator: Any, durationMs: Long) {
        val view = synchronized(lock) { coordinatorToView[coordinator]?.get() } ?: return
        wakeByView(view, durationMs)
    }

    private fun wakeByView(view: Any, durationMs: Long) {
        val now = nowMs()
        val actions = ArrayList<Action>(4)
        synchronized(lock) {
            val vs = views[view] ?: return
            if (vs.ourDeepSleepApplied) return
            vs.wakeUntilMs = maxOf(vs.wakeUntilMs, now + durationMs)
            evaluateViewLocked(vs, now, actions)
            syncGlobalVsyncLocked(actions)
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

    private fun evaluateViewLocked(vs: ViewState, now: Long, actions: MutableList<Action>) {
        cancelPendingEvalLocked(vs, actions)
        val view = vs.viewRef.get()
        if (view == null || !vs.attached || !vs.hostVisible) {
            vs.vsyncPaused = false
            return
        }
        val session = vs.sessionRef?.get()
        if (session == null) {
            restoreActiveStateLocked(vs, view, actions)
            return
        }

        // 优先判定 1：关弹幕且无任何非弹幕覆盖层的白名单点播场景 -> 引擎级 DEEP_SLEEP
        val deepSleepEligible = session.sceneBizAllowed &&
            session.danmakuStateKnown &&
            !session.danmakuVisible &&
            !session.hasAnyNonDanmakuOverlay()

        if (deepSleepEligible) {
            val readyAt = maxOf(vs.wakeUntilMs, session.danmakuOffSinceMs + DANMAKU_OFF_SETTLE_MS)
            if (now >= readyAt) {
                val coord = vs.coordinatorRef?.get()
                if (coord != null) {
                    vs.vsyncPaused = false
                    if (vs.ourMaxFpsApplied) {
                        vs.ourMaxFpsApplied = false
                        actions.add(Action.SetMaxFps(view, vs.hostMaxFps))
                    }
                    if (!vs.ourDeepSleepApplied) {
                        vs.ourDeepSleepApplied = true
                        actions.add(Action.SetCoordinatorVisible(coord, false))
                    }
                    return
                }
            } else {
                if (vs.ourDeepSleepApplied) {
                    vs.ourDeepSleepApplied = false
                    vs.coordinatorRef?.get()?.let { coord ->
                        actions.add(Action.SetCoordinatorVisible(coord, true))
                    }
                }
                vs.vsyncPaused = false
                if (vs.ourMaxFpsApplied) {
                    vs.ourMaxFpsApplied = false
                    actions.add(Action.SetMaxFps(view, vs.hostMaxFps))
                }
                scheduleEvalLocked(vs, readyAt - now, actions)
                return
            }
        }

        // 若此前处于 DEEP_SLEEP 但已不再满足条件，立即唤醒 ViewCoordinator
        if (vs.ourDeepSleepApplied) {
            vs.ourDeepSleepApplied = false
            vs.coordinatorRef?.get()?.let { coord ->
                actions.add(Action.SetCoordinatorVisible(coord, true))
            }
        }

        // 判定 2：视频暂停或播完静止（保留画面上的静止弹幕与字幕，不触碰 ViewCoordinator 可见性）
        if (session.clockKnown && !session.isPlaying) {
            val readyAt = maxOf(vs.wakeUntilMs, session.pausedSinceMs + PAUSE_SETTLE_MS)
            if (now >= readyAt) {
                vs.vsyncPaused = true
                if (!vs.ourMaxFpsApplied) {
                    vs.ourMaxFpsApplied = true
                    actions.add(Action.SetMaxFps(view, PAUSED_FALLBACK_MAX_FPS))
                }
                return
            }
            vs.vsyncPaused = false
            if (vs.ourMaxFpsApplied) {
                vs.ourMaxFpsApplied = false
                actions.add(Action.SetMaxFps(view, vs.hostMaxFps))
            }
            scheduleEvalLocked(vs, readyAt - now, actions)
            return
        }

        // 判定 3：正常播放且需要渲染
        vs.vsyncPaused = false
        if (vs.ourMaxFpsApplied) {
            vs.ourMaxFpsApplied = false
            actions.add(Action.SetMaxFps(view, vs.hostMaxFps))
        }
    }

    private fun restoreActiveStateLocked(vs: ViewState, view: Any, actions: MutableList<Action>) {
        vs.vsyncPaused = false
        if (vs.ourDeepSleepApplied) {
            vs.ourDeepSleepApplied = false
            vs.coordinatorRef?.get()?.let { actions.add(Action.SetCoordinatorVisible(it, true)) }
        }
        if (vs.ourMaxFpsApplied) {
            vs.ourMaxFpsApplied = false
            actions.add(Action.SetMaxFps(view, vs.hostMaxFps))
        }
    }

    private fun scheduleEvalLocked(vs: ViewState, delayMs: Long, actions: MutableList<Action>) {
        val viewRef = vs.viewRef
        val task = Runnable {
            val followUp = ArrayList<Action>(4)
            synchronized(lock) {
                val targetView = viewRef.get() ?: return@synchronized
                val cur = views[targetView] ?: return@synchronized
                cur.pendingEvalTask = null
                evaluateViewLocked(cur, nowMs(), followUp)
                syncGlobalVsyncLocked(followUp)
            }
            executeActions(followUp)
        }
        vs.pendingEvalTask = task
        actions.add(Action.ScheduleEval(delayMs.coerceAtLeast(1L), task))
    }

    private fun cancelPendingEvalLocked(vs: ViewState, actions: MutableList<Action>) {
        val pending = vs.pendingEvalTask ?: return
        vs.pendingEvalTask = null
        actions.add(Action.CancelEval(pending))
    }

    private fun canParkGlobalVsyncLocked(): Boolean {
        var activeVisibleViews = 0
        val it = views.values.iterator()
        while (it.hasNext()) {
            val vs = it.next()
            if (vs.viewRef.get() == null) {
                it.remove()
                continue
            }
            if (!vs.attached || !vs.hostVisible || vs.ourDeepSleepApplied) continue
            activeVisibleViews++
            if (!vs.vsyncPaused) return false
        }
        return activeVisibleViews > 0
    }

    private fun syncGlobalVsyncLocked(actions: MutableList<Action>) {
        if (parkedCookies.isEmpty()) return
        if (!canParkGlobalVsyncLocked()) {
            drainParkedCookiesLocked(actions)
        }
    }

    private fun drainParkedCookiesLocked(actions: MutableList<Action>) {
        if (parkedCookies.isEmpty()) return
        for (i in 0 until parkedCookies.size) {
            actions.add(Action.DeliverVsync(parkedCookies[i]))
        }
        parkedCookies.clear()
    }

    private fun executeActions(actions: List<Action>) {
        if (actions.isEmpty()) return
        var notifyPausedThrottle = false
        var notifyDeepSleep = false
        for (i in 0 until actions.size) {
            when (val action = actions[i]) {
                is Action.CancelEval -> cancelOnMain(action.task)
                is Action.ScheduleEval -> scheduleOnMain(action.delayMs, action.task)
                is Action.DeliverVsync -> {
                    internalVsyncGuard.set(true)
                    try {
                        deliverVsyncCookie(action.cookie)
                    } finally {
                        internalVsyncGuard.remove()
                    }
                }
                is Action.SetMaxFps -> {
                    if (action.fps > 0f && action.fps <= PAUSED_FALLBACK_MAX_FPS && !reportedPausedThrottle) {
                        reportedPausedThrottle = true
                        notifyPausedThrottle = true
                    }
                    runOnMain(Runnable {
                        internalMaxFpsGuard.set(true)
                        try {
                            applyMaxFps(action.view, action.fps)
                        } finally {
                            internalMaxFpsGuard.remove()
                        }
                    })
                }
                is Action.SetCoordinatorVisible -> {
                    if (!action.visible && !reportedDeepSleep) {
                        reportedDeepSleep = true
                        notifyDeepSleep = true
                    }
                    runOnMain(Runnable {
                        internalVisibilityGuard.set(true)
                        try {
                            applyCoordinatorVisibility(action.coordinator, action.visible)
                        } finally {
                            internalVisibilityGuard.remove()
                        }
                    })
                }
            }
        }
        if (notifyPausedThrottle) {
            onFirstPausedThrottle?.invoke()
        }
        if (notifyDeepSleep) {
            onFirstDeepSleep?.invoke()
        }
    }

    companion object {
        internal const val PAUSE_SETTLE_MS = 500L
        internal const val DANMAKU_OFF_SETTLE_MS = 1000L
        internal const val INTERACTION_WAKE_MS = 1500L
        internal const val SURFACE_WAKE_MS = 600L
        internal const val ATTACH_SETTLE_MS = 400L
        internal const val WORK_CHANGE_WAKE_MS = 1500L
        internal const val PAUSED_FALLBACK_MAX_FPS = 0.25f
        private const val PLAYING_RATE_EPSILON = 0.001f
        private const val MAX_PARKED_COOKIES = 16

        internal val SAFE_DEEP_SLEEP_SCENES = setOf(
            "SCENE_DETAIL",
            "SCENE_UGC_DETAIL_OLD",
            "SCENE_OFFLINE",
            "SCENE_VIDEO_PLAYLIST"
        )

        internal val SAFE_DEEP_SLEEP_BIZES = setOf(
            "BIZ_UGC",
            "BIZ_OGV"
        )

        internal fun isSafeSceneAndBizName(sceneName: String?, bizName: String?): Boolean =
            sceneName in SAFE_DEEP_SLEEP_SCENES && bizName in SAFE_DEEP_SLEEP_BIZES

        internal fun isInteractiveOverlayMessageClassName(className: String?): Boolean {
            if (className.isNullOrEmpty()) return false
            return className.contains("InteractiveVideo", ignoreCase = true) ||
                className.contains("OperationCard", ignoreCase = true) ||
                className.contains("AdDanmaku", ignoreCase = true)
        }

        internal fun isActiveSubtitleLanguage(language: String?): Boolean {
            if (language.isNullOrBlank()) return false
            return !language.equals("NULL", ignoreCase = true)
        }
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * 窗口内已挂载的全部 `AbstractComposeView` 均已完成布局且完全离屏时（如 ViewPager 邻页
 * 预创建的追番页 `ComposeView`），暂停该窗口 `Recomposer` 的帧时钟，避免离屏 Compose
 * 动画每帧触发 `AndroidUiDispatcher.doFrame` 与 `ViewRootImpl` 全窗重绘。
 *
 * 严格遵循宿主自身生命周期：外部 `ON_STOP` 暂停期间绝不代为恢复；任意 `ComposeView`
 * 回到可见区或新挂载时，在滚动/布局/绘制的第一帧立即恢复帧时钟，零视觉与状态损失。
 */
internal class HostOffscreenComposeGuard(
    private val pauseFrameClock: (Any) -> Unit,
    private val resumeFrameClock: (Any) -> Unit,
    private val clock: () -> Long = SystemClock::uptimeMillis,
    private val visibilityChecker: (View, Rect) -> Boolean = ::isComposeViewVisible,
    private val laidOutChecker: (View) -> Boolean = { it.width > 0 && it.height > 0 },
    private val mainThreadCheck: () -> Boolean = ::isOnMainThread,
    private val observerFactory: (View) -> HostOffscreenAnimatedDrawableGuard.TreeObserverBinding? =
        ::defaultObserverBinding,
    private val onFirstPaused: (() -> Unit)? = null
) {
    private val statesByRoot = WeakHashMap<View, WindowComposeState>()
    private val statesByRecomposer = WeakHashMap<Any, WindowComposeState>()
    private var inGuardCall = false
    private var reportedFirstPause = false

    fun onRecomposerCreated(anchorView: View, recomposer: Any) {
        if (!mainThreadCheck()) return
        val root = anchorView.rootView ?: anchorView
        val state = statesByRoot.getOrPut(root) { WindowComposeState(root) }
        state.bindRecomposer(recomposer)
        statesByRecomposer[recomposer] = state
        state.sync()
    }

    fun onComposeViewAttached(composeView: View) {
        if (!mainThreadCheck()) return
        val root = composeView.rootView ?: return
        val state = statesByRoot.getOrPut(root) { WindowComposeState(root) }
        state.registerComposeView(composeView)
        state.sync()
    }

    fun onExternalPause(recomposer: Any) {
        if (inGuardCall) return
        val state = statesByRecomposer[recomposer] ?: return
        state.onExternalPause()
    }

    fun onExternalResume(recomposer: Any) {
        if (inGuardCall) return
        val state = statesByRecomposer[recomposer] ?: return
        state.onExternalResume()
    }

    internal fun isPausedByGuard(rootView: View): Boolean = statesByRoot[rootView]?.pausedByGuard == true

    internal fun trackedComposeViewCount(rootView: View): Int = statesByRoot[rootView]?.composeViewCount() ?: 0

    private inner class WindowComposeState(rootView: View) :
        ViewTreeObserver.OnScrollChangedListener,
        ViewTreeObserver.OnGlobalLayoutListener,
        ViewTreeObserver.OnPreDrawListener,
        View.OnAttachStateChangeListener {
        private val rootRef = WeakReference(rootView)
        private var recomposerRef: WeakReference<Any>? = null
        private val composeViews = WeakHashMap<View, View.OnAttachStateChangeListener>()
        private val rect = Rect()
        private var observer: HostOffscreenAnimatedDrawableGuard.TreeObserverBinding? = null
        private var observing = false
        private var rootAttachInstalled = false
        private var externallyPaused = false
        private var lastPreDrawCheckMs = Long.MIN_VALUE
        var pausedByGuard = false
            private set

        fun bindRecomposer(recomposer: Any) {
            recomposerRef = WeakReference(recomposer)
            externallyPaused = false
            pausedByGuard = false
        }

        fun registerComposeView(view: View) {
            if (composeViews.containsKey(view)) return
            val detachListener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) = HostThreadGuard.run("host.compose.guard.cv_detach") {
                    v.removeOnAttachStateChangeListener(this)
                    composeViews.remove(v)
                    sync()
                }
            }
            composeViews[view] = detachListener
            view.addOnAttachStateChangeListener(detachListener)
            ensureObserving()
        }

        fun composeViewCount(): Int = composeViews.size

        fun onExternalPause() {
            externallyPaused = true
            pausedByGuard = false
        }

        fun onExternalResume() {
            externallyPaused = false
            pausedByGuard = false
            sync()
        }

        fun sync() {
            val root = rootRef.get()
            val recomposer = recomposerRef?.get()
            if (root == null || !root.isAttachedToWindow) {
                stopObserving()
                return
            }
            pruneDetachedComposeViews()
            if (composeViews.isEmpty()) {
                if (pausedByGuard && !externallyPaused && recomposer != null) {
                    invokeResume(recomposer)
                }
                stopObserving()
                return
            }
            ensureObserving()
            if (recomposer == null || externallyPaused) return

            var allLaidOutAndOffscreen = true
            for (cv in composeViews.keys) {
                // 未完成首次布局的 ComposeView 先放行，确保首帧组合正常建立。
                if (!laidOutChecker(cv) || visibilityChecker(cv, rect)) {
                    allLaidOutAndOffscreen = false
                    break
                }
            }

            if (allLaidOutAndOffscreen) {
                if (!pausedByGuard) {
                    invokePause(recomposer)
                }
            } else {
                if (pausedByGuard) {
                    invokeResume(recomposer)
                }
            }
        }

        private fun invokePause(recomposer: Any) {
            inGuardCall = true
            try {
                pauseFrameClock(recomposer)
                pausedByGuard = true
            } finally {
                inGuardCall = false
            }
            if (!reportedFirstPause) {
                reportedFirstPause = true
                onFirstPaused?.invoke()
            }
        }

        private fun invokeResume(recomposer: Any) {
            inGuardCall = true
            try {
                resumeFrameClock(recomposer)
                pausedByGuard = false
            } finally {
                inGuardCall = false
            }
        }

        private fun pruneDetachedComposeViews() {
            val iterator = composeViews.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (!entry.key.isAttachedToWindow) {
                    entry.key.removeOnAttachStateChangeListener(entry.value)
                    iterator.remove()
                }
            }
        }

        private fun ensureObserving() {
            val root = rootRef.get() ?: return
            if (!root.isAttachedToWindow) return
            if (!rootAttachInstalled) {
                root.addOnAttachStateChangeListener(this)
                rootAttachInstalled = true
            }
            val current = observerFactory(root) ?: return
            if (!current.isAlive) return
            if (observing && current.matches(observer)) return
            stopObserving()
            current.addOnScrollChangedListener(this)
            current.addOnGlobalLayoutListener(this)
            current.addOnPreDrawListener(this)
            observer = current
            observing = true
            lastPreDrawCheckMs = clock()
        }

        private fun stopObserving() {
            val current = observer
            if (current != null && current.isAlive) {
                current.removeOnScrollChangedListener(this)
                current.removeOnGlobalLayoutListener(this)
                current.removeOnPreDrawListener(this)
            }
            observer = null
            observing = false
        }

        override fun onScrollChanged() = HostThreadGuard.run("host.compose.guard.scroll") {
            sync()
        }

        override fun onGlobalLayout() = HostThreadGuard.run("host.compose.guard.layout") {
            sync()
        }

        override fun onPreDraw(): Boolean = HostThreadGuard.call("host.compose.guard.predraw", true) {
            if (composeViews.isEmpty()) {
                stopObserving()
                return@call true
            }
            val now = clock()
            if (lastPreDrawCheckMs != Long.MIN_VALUE && now - lastPreDrawCheckMs < PREDRAW_SYNC_INTERVAL_MS) {
                return@call true
            }
            lastPreDrawCheckMs = now
            sync()
            true
        }

        override fun onViewAttachedToWindow(v: View) = HostThreadGuard.run("host.compose.guard.root_attach") {
            if (composeViews.isNotEmpty()) ensureObserving()
        }

        override fun onViewDetachedFromWindow(v: View) = HostThreadGuard.run("host.compose.guard.root_detach") {
            stopObserving()
            for ((cv, listener) in composeViews.entries.toList()) {
                cv.removeOnAttachStateChangeListener(listener)
            }
            composeViews.clear()
            recomposerRef?.get()?.let { statesByRecomposer.remove(it) }
            recomposerRef = null
            pausedByGuard = false
            v.removeOnAttachStateChangeListener(this)
            rootAttachInstalled = false
            if (statesByRoot[v] === this) statesByRoot.remove(v)
        }
    }

    companion object {
        private const val PREDRAW_SYNC_INTERVAL_MS = 80L

        private fun isOnMainThread(): Boolean {
            val main = Looper.getMainLooper() ?: return true
            return Looper.myLooper() === main
        }

        internal fun isComposeViewVisible(view: View, rect: Rect): Boolean {
            if (!view.isAttachedToWindow) return false
            if (!HostViewVisibility.visible(view, rect)) return false
            return rect.width() > 0 && rect.height() > 0
        }

        private fun defaultObserverBinding(root: View): HostOffscreenAnimatedDrawableGuard.TreeObserverBinding? =
            HostOffscreenAnimatedDrawableGuard.defaultTreeObserverBinding(root)
    }
}

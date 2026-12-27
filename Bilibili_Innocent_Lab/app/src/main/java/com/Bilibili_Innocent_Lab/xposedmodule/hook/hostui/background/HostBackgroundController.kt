// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.background

import android.graphics.Bitmap
import android.content.Context
import android.os.SystemClock
import android.view.ViewGroup
import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostRecyclerTypes
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostUiExecutors
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import io.github.jichuo1.meguviz.android.runtime.platform.MainThreadDispatcher
import java.util.WeakHashMap

/** 挂在已识别的内容列表或页面根容器，不插入叠层、不修改 Fragment 可见性。 */
internal class HostBackgroundController(private val config: HostBackgroundConfig, private val onError: (Throwable) -> Unit,
    private val onApplied: () -> Unit = {},
    private val imageLoader: (Context, HostBackgroundConfig) -> Bitmap? = HostBackgroundImages::load,
    private val uptimeMs: () -> Long = SystemClock::uptimeMillis) {
    private class Surface(val drawable: HostBackgroundDrawable, val position: HostBackgroundListPosition) {
        var contentOffset = 0L
        var mayBeAtTop = true
        var lastScrollDownAtMs = 0L
        val topCheckGate = HostBackgroundScrollPolicy.ListTopCheckGate()
    }
    private val surfaces = WeakHashMap<ViewGroup, Surface>()
    private val loadingFooter = HostBackgroundLoadingFooter()
    private val loadStateLock = Any()
    private var image: Bitmap? = null
    @Volatile private var loadInFlight = false
    private var loadFailedAttempts = 0
    private var nextLoadRetryAtMs = 0L
    private var loadErrorReported = false
    private var applied = false
    val requiresNight: Boolean get() = config.preset.isCelestial

    init {
        synchronized(controllerLock) { liveControllers[this] = Unit }
    }

    // 卡片与背景速度为 2:1；先累计内容距离再换算，避免逐帧整数舍入丢失慢速滚动。
    fun scroll(list: ViewGroup, dy: Int) {
        if (dy == 0 || config.preset == HostBackgroundPreset.CUSTOM) return
        val state = surfaces[list] ?: return
        // 列表可能在中途恢复或替换；原点尚未确认时也必须响应向上滚动，不能锁死在零。
        state.contentOffset += dy
        if (dy > 0) {
            state.mayBeAtTop = false
            state.lastScrollDownAtMs = safeUptimeMs()
        } else {
            state.mayBeAtTop = true
        }
        state.drawable.scrollOffset = state.contentOffset / 2
    }

    fun pageOffset(page: ViewGroup, offset: Long) {
        if (config.preset != HostBackgroundPreset.CUSTOM) surfaces[page]?.drawable?.scrollOffset = offset / 2
    }

    fun prepareList(list: ViewGroup) = loadingFooter.apply(list)

    fun release(view: ViewGroup) {
        val state = surfaces.remove(view) ?: return
        if (view.background === state.drawable) view.background = null
    }

    fun apply(list: ViewGroup, night: Boolean) {
        if (!config.enabled) return
        // 动态的凝光卡片在列表后方的兄弟层，壁纸必须位于整页后面。
        val page = HostBackgroundPages.owner(list)
        val pageKind = page?.let { HostBackgroundPages.kind(it) }
        val wallpaperOwner = page?.let(HostBackgroundPages::sharedWallpaperOwner)
        if (wallpaperOwner != null) {
            release(list)
            apply(wallpaperOwner, night)
            return
        }
        if (page != null && page !== list && pageKind != HostBackgroundPagePolicy.Kind.FEED && pageKind != HostBackgroundPagePolicy.Kind.LIVE) {
            apply(page, night)
            return
        }
        // 收藏夹内的横向预览属于外层列表内容，不能各自重画一块从原点开始的壁纸。
        // 页面根容器已经确定，不能再越过它提升到承载整个详情页的外层 RecyclerView。
        var ancestor = if (page === list) null else list.parent as? View
        var pageList = list
        while (ancestor != null) {
            if (ancestor is ViewGroup && isRecycler(ancestor.javaClass)) pageList = ancestor
            ancestor = ancestor.parent as? View
        }
        if (pageList !== list) { apply(pageList, night); return }
        val state = surfaces.getOrPut(list) {
            Surface(HostBackgroundDrawable(config, night, image), HostBackgroundListPosition(list.javaClass))
        }
        val surface = state.drawable
        // 稳定布局中首条内容确实回到顶部才归零，不能依赖滚动条的临时边界报告。
        if (config.preset != HostBackgroundPreset.CUSTOM) {
            val childCount = list.childCount
            val firstChild = if (childCount > 0) list.getChildAt(0) else null
            val firstChildTop = firstChild?.top ?: 0
            val firstChildId = System.identityHashCode(firstChild)
            if (state.topCheckGate.shouldCheck(
                    offset = state.contentOffset,
                    mayBeAtTop = state.mayBeAtTop,
                    lastScrollDownUptimeMs = state.lastScrollDownAtMs,
                    nowUptimeMs = safeUptimeMs(),
                    childCount = childCount,
                    firstChildTop = firstChildTop,
                    firstChildIdentity = firstChildId
                )
            ) {
                if (state.position.isAtTop(list)) {
                    state.contentOffset = 0L
                    state.mayBeAtTop = true
                    state.topCheckGate.reset()
                    surface.scrollOffset = 0L
                } else {
                    state.topCheckGate.recordNotAtTop(
                        offset = state.contentOffset,
                        childCount = childCount,
                        firstChildTop = firstChildTop,
                        firstChildIdentity = firstChildId
                    )
                }
            }
        }
        if (surface.night != night) { surface.night = night; surface.invalidateSelf() }
        if (list.background !== surface) list.background = surface
        // 加载更多尾项有独立的换肤背景，绘制前透出同一条连续壁纸。
        loadingFooter.apply(list)
        if (!applied) { applied = true; onApplied() }
        if (config.preset != HostBackgroundPreset.CUSTOM || image != null) return
        val nowMs = uptimeMs()
        val canStart = synchronized(loadStateLock) {
            if (!shouldAttemptCustomLoad(loadInFlight, loadFailedAttempts, nextLoadRetryAtMs, nowMs)) {
                false
            } else {
                loadInFlight = true
                true
            }
        }
        if (!canStart) return
        val app = list.context.applicationContext
        val submitted = runCatching {
            worker.execute(HostThreadGuard.runnable("host.background.worker") {
                // 模块线程上的逃逸异常同样杀进程；默认加载器自己兜住解码失败，但加载器可注入。
                // 抛异常与加载不到走同一条失败通知，并按有界退避重试，避免瞬态失败永久锁死。
                val loaded = HostThreadGuard.call<Bitmap?>("host.background.load", null) { imageLoader(app, config) }
                // 首个列表可能已经退出；View.post 会等待它重新 attach，甚至永远丢失加载结果。
                // 控制器共用图片，完成通知必须独立于任何一页的窗口生命周期。
                val posted = main.post(HostThreadGuard.runnable("host.background.apply") {
                    if (loaded == null) {
                        recordCustomLoadFailure(uptimeMs())
                    } else {
                        synchronized(loadStateLock) {
                            loadInFlight = false
                            loadFailedAttempts = 0
                            nextLoadRetryAtMs = 0L
                        }
                        image = loaded
                        // 每个列表持有自己的 Drawable，共享只读位图，避免 Drawable callback 串页。
                        for ((view, old) in surfaces.toMap()) {
                            val next = HostBackgroundDrawable(config, old.drawable.night, loaded)
                            surfaces[view] = Surface(next, old.position)
                            view.background = next
                        }
                    }
                })
                if (!posted) {
                    try { loaded?.recycle() } catch (_: Throwable) {}
                    recordCustomLoadFailure(uptimeMs())
                }
            })
        }.isSuccess
        if (!submitted) {
            recordCustomLoadFailure(nowMs)
        }
    }

    private fun recordCustomLoadFailure(nowMs: Long) {
        val shouldNotify = synchronized(loadStateLock) {
            loadInFlight = false
            loadFailedAttempts++
            nextLoadRetryAtMs = nowMs + retryBackoffMs(loadFailedAttempts)
            if (!loadErrorReported) {
                loadErrorReported = true
                true
            } else {
                false
            }
        }
        if (shouldNotify) {
            onError(IllegalStateException("Custom host background unavailable; using aurora"))
        }
    }

    private fun safeUptimeMs(): Long = try {
        uptimeMs()
    } catch (_: Throwable) {
        0L
    }

    private val recyclerLock = Any()
    private val recyclerTypes = HostRecyclerTypes(
        excludeViewPager2 = true,
        maxEntries = MAX_RECYCLER_TYPES,
        maxDepth = 24,
        clearOnOverflow = true
    )
    private fun isRecycler(type: Class<*>): Boolean = synchronized(recyclerLock) {
        recyclerTypes.matches(type)
    }

    fun trimCaches() {
        synchronized(recyclerLock) { recyclerTypes.clear() }
    }

    companion object {
        private const val MAX_RECYCLER_TYPES = 128
        internal const val MAX_LOAD_RETRIES = 3
        private const val BASE_RETRY_BACKOFF_MS = 2_000L
        private val controllerLock = Any()
        private val liveControllers = WeakHashMap<HostBackgroundController, Unit>()
        private val main by lazy { MainThreadDispatcher() }
        internal val worker by lazy { HostUiExecutors.newSingleThreadPool("host-background") }

        internal fun shouldAttemptCustomLoad(
            inFlight: Boolean,
            failedAttempts: Int,
            nextRetryAtMs: Long,
            nowMs: Long
        ): Boolean = !inFlight && failedAttempts < MAX_LOAD_RETRIES && (failedAttempts == 0 || nowMs >= nextRetryAtMs)

        internal fun retryBackoffMs(failedAttempts: Int): Long =
            BASE_RETRY_BACKOFF_MS shl (failedAttempts - 1).coerceIn(0, 3)

        fun trimAllCaches() {
            val snapshot = synchronized(controllerLock) { liveControllers.keys.toList() }
            snapshot.forEach { it.trimCaches() }
        }
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.AbsSeekBar
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RatingBar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.InjectedUiMessages
import io.github.jichuo1.meguviz.android.extensions.removeSelf
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/**
 * 商单进度条高亮与可点击极简起止跳转标记覆盖层（B 站暖金与品牌粉风格）。
 *
 * 采用双层分离方案：
 * 1. **轨道高亮层（`seekBar.overlay`）**：直接叠加在宿主 SeekBar 的 `ViewOverlay` 上绘制半透明 B 站暖金高亮带
 *    与起止细刻度竖线。不替换宿主 `progressDrawable` / `PlayerSeekWidget3` 自定义轨道 / 高能曲线，
 *    且天然与控制栏的淡入淡出 (`alpha`)、平移、裁剪及旋转同帧同步。
 * 2. **可点击极简矢量起止标记层（`root` 顶部锚定暗夜微胶囊）**：仅在视频存在有效商单且当前 SeekBar 可见时激活；
 *    紧贴进度条上方渲染纯矢量抗锯齿起止图标（起点暖浅金圆角三角、终点 B 站粉快进到尾 `▸|`），
 *    视觉极小降遮挡并通过透明外延区保持手指易点性，控制栏隐藏时立即切为 `View.GONE`。
 *
 * 所有宿主线程回调均经 [HostThreadGuard] 隔离，预绘制回调故障开放返回 `true`，不强持有宿主 View。
 */
internal class SponsorSeekBarOverlay(
    root: FrameLayout,
    private val isStory: Boolean = false,
    private val tailGuardMs: Long = 0L,
    private val onActiveOverlayTopChanged: ((Int?) -> Unit)? = null,
    private val onMarkerClick: (SponsorPlaybackPolicy.Range, Boolean, Long) -> Unit
) {
    private data class MarkerClickTarget(
        val range: SponsorPlaybackPolicy.Range,
        val isStart: Boolean,
        val targetMs: Long
    )

    private val rootRef = WeakReference(root)
    private var activeSeekBarRef = WeakReference<AbsSeekBar>(null)
    private var markerHostRef = WeakReference<FrameLayout>(null)

    private val highlightDrawable = SegmentHighlightDrawable(isStory)
    private val rootLoc = IntArray(2)
    private val seekLoc = IntArray(2)
    private val scanStack = ArrayList<View>(32)
    private val scanDepth = ArrayList<Int>(32)
    private val candidateClassChain = ArrayList<String>(8)
    private val candidateAncestorClasses = ArrayList<String>(8)
    private val candidateAncestorIds = ArrayList<String>(8)

    private var ranges: List<SponsorPlaybackPolicy.Range> = emptyList()
    private var durationMs: Long = 0L
    private var messages: InjectedUiMessages? = null
    private var rangesGeneration: Int = 0

    private var preDrawListener: ViewTreeObserver.OnPreDrawListener? = null
    private var preDrawAttached = false
    private var lastScanUptimeMs = 0L
    private var hadVisibleSeekBarLastFrame = false
    private var activeSeekBarIsPassive = false
    private var cachedEntryIdentity = 0
    private var cachedEntryViewId = View.NO_ID
    private var cachedEntryName: String? = null

    // 复用原始浮点字段返回轨道上下边界，避免热路径分配 Pair。
    private var resolvedTrackTop = 0f
    private var resolvedTrackBottom = 0f

    // 上次同步快照：含进度条几何、progressDrawable 动画边界、窗口尺寸与安全区；无变化时 120Hz 零分配短路。
    private var lastSeekBarIdentity = 0
    private var lastSeekX = Int.MIN_VALUE
    private var lastSeekY = Int.MIN_VALUE
    private var lastSeekW = -1
    private var lastSeekH = -1
    private var lastPadL = -1
    private var lastPadT = -1
    private var lastPadR = -1
    private var lastPadB = -1
    private var lastPdTop = Int.MIN_VALUE
    private var lastPdBottom = Int.MIN_VALUE
    private var lastThumbCy = Int.MIN_VALUE
    private var lastRootW = -1
    private var lastRootH = -1
    private var lastHostChildCount = -1
    private var lastInsetL = -1
    private var lastInsetT = -1
    private var lastInsetR = -1
    private var lastInsetB = -1
    private var lastRtl = false
    private var lastShowMarkers = false
    private var lastAlphaBucket = -1
    private var lastAppliedGeneration = -1
    private var lastReportedOverlayTopPx: Int? = null

    fun update(
        newRanges: List<SponsorPlaybackPolicy.Range>,
        newDurationMs: Long,
        newMessages: InjectedUiMessages
    ) {
        if (newRanges.isEmpty() || newDurationMs <= 0L) {
            clear()
            return
        }
        val changed = newDurationMs != durationMs ||
            !SponsorSeekBarLayoutPolicy.sameRanges(newRanges, ranges) ||
            messages != newMessages
        ranges = newRanges
        durationMs = newDurationMs
        messages = newMessages
        if (changed) {
            rangesGeneration++
            lastAppliedGeneration = -1
            // 清空旧视频/旧片段残影，避免隐藏态进度条淡入首帧闪现上一视频高亮。
            highlightDrawable.clearSpans()
        }
        ensurePreDrawAttached()
        syncNow(forceScan = true)
    }

    fun clear() {
        ranges = emptyList()
        durationMs = 0L
        rangesGeneration++
        detachPreDraw()
        detachHighlightFromCurrentSeekBar()
        removeMarkerHost()
        reportOverlayTop(null)
        resetSnapshot()
    }

    private fun ensurePreDrawAttached() {
        if (preDrawAttached) return
        val root = rootRef.get() ?: return
        val observer = root.viewTreeObserver
        if (!observer.isAlive) return
        val listener = preDrawListener ?: ViewTreeObserver.OnPreDrawListener {
            HostThreadGuard.call("sponsorblock.seekbar.predraw", true) {
                syncNow(forceScan = false)
                true
            }
        }.also { preDrawListener = it }
        observer.addOnPreDrawListener(listener)
        preDrawAttached = true
    }

    private fun detachPreDraw() {
        if (!preDrawAttached) return
        val listener = preDrawListener
        val root = rootRef.get()
        if (listener != null && root != null) {
            val observer = root.viewTreeObserver
            if (observer.isAlive) {
                runCatching { observer.removeOnPreDrawListener(listener) }
            }
        }
        preDrawAttached = false
    }

    private fun detachHighlightFromCurrentSeekBar() {
        val current = activeSeekBarRef.get()
        if (current != null) {
            runCatching { current.overlay.remove(highlightDrawable) }
        }
        activeSeekBarRef = WeakReference(null)
    }

    private fun removeMarkerHost() {
        val host = markerHostRef.get()
        if (host != null) {
            runCatching { host.removeSelf() }
        }
        markerHostRef = WeakReference(null)
    }

    private fun resetSnapshot() {
        hadVisibleSeekBarLastFrame = false
        activeSeekBarIsPassive = false
        cachedEntryIdentity = 0
        cachedEntryViewId = View.NO_ID
        cachedEntryName = null
        lastSeekBarIdentity = 0
        lastSeekX = Int.MIN_VALUE
        lastSeekY = Int.MIN_VALUE
        lastSeekW = -1
        lastSeekH = -1
        lastPadL = -1
        lastPadT = -1
        lastPadR = -1
        lastPadB = -1
        lastPdTop = Int.MIN_VALUE
        lastPdBottom = Int.MIN_VALUE
        lastThumbCy = Int.MIN_VALUE
        lastRootW = -1
        lastRootH = -1
        lastHostChildCount = -1
        lastInsetL = -1
        lastInsetT = -1
        lastInsetR = -1
        lastInsetB = -1
        lastRtl = false
        lastShowMarkers = false
        lastAlphaBucket = -1
        lastAppliedGeneration = -1
    }

    private fun syncNow(forceScan: Boolean) {
        val root = rootRef.get()
        if (root == null || !root.isAttachedToWindow) {
            detachPreDraw()
            hideMarkerHostOnly()
            return
        }
        if (ranges.isEmpty() || durationMs <= 0L) {
            hideMarkerHostOnly()
            return
        }

        val rootW = root.width
        val rootH = root.height
        if (rootW <= 0 || rootH <= 0) {
            hideMarkerHostOnly()
            return
        }
        val hostChildCount = root.childCount - if (markerHostRef.get()?.parent === root) 1 else 0
        val rootStructureChanged = (lastRootW > 0 && lastRootH > 0 && (rootW != lastRootW || rootH != lastRootH)) ||
            (lastHostChildCount >= 0 && hostChildCount != lastHostChildCount)

        val seekBar = resolveActiveSeekBar(root, forceScan, rootStructureChanged)
        if (seekBar == null) {
            lastRootW = rootW
            lastRootH = rootH
            lastHostChildCount = hostChildCount
            hideMarkerHostOnly()
            return
        }

        val effectiveAlpha = computeEffectiveAlpha(seekBar, root)
        if (!seekBar.isShown || seekBar.width <= 0 || seekBar.height <= 0 || effectiveAlpha < MIN_VISIBLE_ALPHA) {
            hideMarkerHostOnly()
            return
        }

        root.getLocationInWindow(rootLoc)
        seekBar.getLocationInWindow(seekLoc)
        val relX = seekLoc[0] - rootLoc[0]
        val relY = seekLoc[1] - rootLoc[1]
        val w = seekBar.width
        val h = seekBar.height
        if (!SponsorSeekBarLayoutPolicy.isRectIntersectingViewport(relX, relY, w, h, rootW, rootH)) {
            hideMarkerHostOnly()
            return
        }

        val padL = seekBar.paddingLeft
        val padT = seekBar.paddingTop
        val padR = seekBar.paddingRight
        val padB = seekBar.paddingBottom
        val pdBounds = seekBar.progressDrawable?.bounds
        val pdTop = pdBounds?.top ?: Int.MIN_VALUE
        val pdBottom = pdBounds?.bottom ?: Int.MIN_VALUE
        val thumbBounds = seekBar.thumb?.bounds
        val thumbCy = if (thumbBounds != null && thumbBounds.height() > 0) thumbBounds.centerY() else Int.MIN_VALUE
        val windowInsets = ViewCompat.getRootWindowInsets(root)
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val insetL = windowInsets?.left ?: 0
        val insetT = windowInsets?.top ?: 0
        val insetR = windowInsets?.right ?: 0
        val insetB = windowInsets?.bottom ?: 0
        val isRtl = seekBar.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val density = seekBar.resources.displayMetrics.density
        val identity = System.identityHashCode(seekBar)
        val entryName = resolveCachedResourceEntryName(seekBar, identity)
        val showMarkers = SponsorSeekBarLayoutPolicy.shouldShowInteractiveMarkers(
            heightPx = h,
            density = density,
            isEnabled = seekBar.isEnabled,
            isPressed = seekBar.isPressed,
            resourceEntryName = entryName
        )
        activeSeekBarIsPassive = !showMarkers && !seekBar.isPressed
        val alphaBucket = (effectiveAlpha * 50f).roundToInt().coerceIn(0, 50)

        if (identity == lastSeekBarIdentity &&
            relX == lastSeekX &&
            relY == lastSeekY &&
            w == lastSeekW &&
            h == lastSeekH &&
            padL == lastPadL &&
            padT == lastPadT &&
            padR == lastPadR &&
            padB == lastPadB &&
            pdTop == lastPdTop &&
            pdBottom == lastPdBottom &&
            thumbCy == lastThumbCy &&
            rootW == lastRootW &&
            rootH == lastRootH &&
            insetL == lastInsetL &&
            insetT == lastInsetT &&
            insetR == lastInsetR &&
            insetB == lastInsetB &&
            isRtl == lastRtl &&
            showMarkers == lastShowMarkers &&
            lastAppliedGeneration == rangesGeneration
        ) {
            if (!showMarkers) {
                hideMarkerHostOnly()
            } else {
                markerHostRef.get()?.let { host ->
                    if (host.visibility != View.VISIBLE) host.visibility = View.VISIBLE
                    if (alphaBucket != lastAlphaBucket) {
                        lastAlphaBucket = alphaBucket
                        host.alpha = if (isStory) effectiveAlpha * STORY_MARKER_ALPHA else effectiveAlpha
                    }
                }
            }
            return
        }

        lastSeekBarIdentity = identity
        lastSeekX = relX
        lastSeekY = relY
        lastSeekW = w
        lastSeekH = h
        lastPadL = padL
        lastPadT = padT
        lastPadR = padR
        lastPadB = padB
        lastPdTop = pdTop
        lastPdBottom = pdBottom
        lastThumbCy = thumbCy
        lastRootW = rootW
        lastRootH = rootH
        lastHostChildCount = hostChildCount
        lastInsetL = insetL
        lastInsetT = insetT
        lastInsetR = insetR
        lastInsetB = insetB
        lastRtl = isRtl
        lastShowMarkers = showMarkers
        lastAlphaBucket = alphaBucket
        lastAppliedGeneration = rangesGeneration

        val trackLeft = padL.toFloat()
        val trackRight = (w - padR).toFloat()
        if (trackRight <= trackLeft) {
            hideMarkerHostOnly()
            return
        }

        val spans = SponsorSeekBarLayoutPolicy.computeSpans(
            ranges = ranges,
            durationMs = durationMs,
            trackLeftPx = trackLeft,
            trackRightPx = trackRight,
            isRtl = isRtl,
            minVisualWidthPx = maxOf(2.5f * density, 3f)
        )
        if (spans.isEmpty()) {
            highlightDrawable.update(emptyList(), 0f, 0f, w, h, density, isRtl)
            hideMarkerHostOnly()
            return
        }

        // 1. 更新 SeekBar.overlay 上的轨道高亮带（拖动放大/贴底模式变化亦实时跟随）
        resolveTrackVerticalBounds(seekBar, density)
        highlightDrawable.update(spans, resolvedTrackTop, resolvedTrackBottom, w, h, density, isRtl)

        // 2. 更新可点击极简起止跳转标记（拖动预览期/常驻底部细条/禁用态仅保留高亮带，不遮挡缩略图或字幕）
        if (!showMarkers) {
            hideMarkerHostOnly(
                keepOverlayTopPx = if (seekBar.isPressed) (relY + resolvedTrackTop).roundToInt() else null
            )
            return
        }
        updateMarkers(
            root = root,
            seekBar = seekBar,
            spans = spans,
            seekRelX = relX,
            seekRelY = relY,
            trackLeftInSeek = trackLeft,
            trackRightInSeek = trackRight,
            trackTopInSeek = resolvedTrackTop,
            trackBottomInSeek = resolvedTrackBottom,
            insetLeft = insetL,
            insetTop = insetT,
            insetRight = insetR,
            insetBottom = insetB,
            isRtl = isRtl,
            effectiveAlpha = effectiveAlpha,
            density = density
        )
    }

    private fun resolveActiveSeekBar(
        root: FrameLayout,
        forceScan: Boolean,
        rootStructureChanged: Boolean
    ): AbsSeekBar? {
        val current = activeSeekBarRef.get()
        val now = SystemClock.uptimeMillis()
        if (!forceScan && !rootStructureChanged && current != null && isSeekBarCurrentlyVisible(current, root)) {
            hadVisibleSeekBarLastFrame = true
            if (!activeSeekBarIsPassive || now - lastScanUptimeMs < SCAN_THROTTLE_MS) {
                return current
            }
        }
        val justBecameHidden = hadVisibleSeekBarLastFrame
        hadVisibleSeekBarLastFrame = false
        // 横竖屏尺寸/容器层级变化或活跃 SeekBar 刚失活的当帧立即重扫（0 帧切换）；持续隐藏态按节流跳过。
        val immediateRescan = forceScan || rootStructureChanged || justBecameHidden
        if (!immediateRescan && now - lastScanUptimeMs < SCAN_THROTTLE_MS) {
            return null
        }
        lastScanUptimeMs = now
        val found = findBestVisibleSeekBar(root)
        if (found != null) {
            if (found !== current) {
                detachHighlightFromCurrentSeekBar()
                activeSeekBarRef = WeakReference(found)
                runCatching { found.overlay.add(highlightDrawable) }
                lastSeekBarIdentity = 0
                activeSeekBarIsPassive = false
            }
            hadVisibleSeekBarLastFrame = true
            return found
        }
        if (current != null && (!current.isAttachedToWindow || isSeekBarCurrentlyVisible(current, root))) {
            detachHighlightFromCurrentSeekBar()
            lastSeekBarIdentity = 0
            activeSeekBarIsPassive = false
        }
        return null
    }

    private fun isSeekBarCurrentlyVisible(seekBar: AbsSeekBar, root: FrameLayout): Boolean {
        if (!seekBar.isAttachedToWindow || !seekBar.isShown || seekBar.width <= 0 || seekBar.height <= 0) {
            return false
        }
        if (computeEffectiveAlpha(seekBar, root) < MIN_VISIBLE_ALPHA) return false
        root.getLocationInWindow(rootLoc)
        seekBar.getLocationInWindow(seekLoc)
        return SponsorSeekBarLayoutPolicy.isRectIntersectingViewport(
            relX = seekLoc[0] - rootLoc[0],
            relY = seekLoc[1] - rootLoc[1],
            width = seekBar.width,
            height = seekBar.height,
            rootWidth = root.width,
            rootHeight = root.height
        )
    }

    private fun findBestVisibleSeekBar(root: FrameLayout): AbsSeekBar? {
        val rootW = root.width
        val rootH = root.height
        if (rootW <= 0 || rootH <= 0) return null
        root.getLocationInWindow(rootLoc)
        val density = root.resources.displayMetrics.density

        scanStack.clear()
        scanDepth.clear()
        scanStack.add(root)
        scanDepth.add(0)
        var best: AbsSeekBar? = null
        var bestPriority = Int.MIN_VALUE
        var bestWidth = -1
        var visited = 0

        try {
            while (scanStack.isNotEmpty() && visited < MAX_SCAN_NODES) {
                val lastIdx = scanStack.size - 1
                val view = scanStack.removeAt(lastIdx)
                val depth = scanDepth.removeAt(lastIdx)
                visited++
                if (view.visibility != View.VISIBLE || view.alpha < MIN_VISIBLE_ALPHA) continue

                if (view is AbsSeekBar && view.isAttachedToWindow && view.isShown && view.width > 0 && view.height > 0) {
                    if (view !is RatingBar) {
                        view.getLocationInWindow(seekLoc)
                        val relX = seekLoc[0] - rootLoc[0]
                        val relY = seekLoc[1] - rootLoc[1]
                        if (SponsorSeekBarLayoutPolicy.isRectIntersectingViewport(relX, relY, view.width, view.height, rootW, rootH) &&
                            computeEffectiveAlpha(view, root) >= MIN_VISIBLE_ALPHA
                        ) {
                            val entryName = resolveResourceEntryName(view)
                            collectClassHierarchy(view, candidateClassChain)
                            val hasCompactIconHudParent = collectAncestorContext(
                                seekBar = view,
                                root = root,
                                outClasses = candidateAncestorClasses,
                                outIds = candidateAncestorIds
                            )
                            val priority = SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(
                                SponsorSeekBarLayoutPolicy.SeekBarCandidateContext(
                                    classHierarchy = candidateClassChain,
                                    resourceEntryName = entryName,
                                    ancestorClassNames = candidateAncestorClasses,
                                    ancestorResourceEntryNames = candidateAncestorIds,
                                    widthPx = view.width,
                                    heightPx = view.height,
                                    rootWidthPx = rootW,
                                    density = density,
                                    isEnabled = view.isEnabled,
                                    hasThumb = view.thumb != null,
                                    isRatingBar = false,
                                    isStory = isStory,
                                    hasCompactIconSiblingHudParent = hasCompactIconHudParent
                                )
                            )
                            if (priority >= 0 && (priority > bestPriority || (priority == bestPriority && view.width > bestWidth))) {
                                best = view
                                bestPriority = priority
                                bestWidth = view.width
                            }
                        }
                    }
                    continue
                }

                if (depth >= MAX_SCAN_DEPTH || view !is ViewGroup) continue
                // 跳过模块自身挂载的标记容器与评论/推荐长列表，避免大量列表项耗尽节点预算。
                if (view === markerHostRef.get()) continue
                if (isSkippableListContainer(view)) continue
                // 正序压栈使 LIFO 优先遍历最高 Z 序子分支（如横屏全屏播放容器与顶层控制栏），
                // 避免详情页底部简介/评论树耗尽节点预算。
                for (index in 0 until view.childCount) {
                    val child = view.getChildAt(index) ?: continue
                    if (child.visibility == View.VISIBLE && child.alpha >= MIN_VISIBLE_ALPHA) {
                        scanStack.add(child)
                        scanDepth.add(depth + 1)
                    }
                }
            }
        } finally {
            scanStack.clear()
            scanDepth.clear()
            candidateClassChain.clear()
            candidateAncestorClasses.clear()
            candidateAncestorIds.clear()
        }
        return best
    }

    private fun collectClassHierarchy(seekBar: AbsSeekBar, out: ArrayList<String>) {
        out.clear()
        var cls: Class<*>? = seekBar.javaClass
        var hops = 0
        while (cls != null &&
            cls != AbsSeekBar::class.java &&
            AbsSeekBar::class.java.isAssignableFrom(cls) &&
            hops < MAX_CLASS_HIERARCHY_HOPS
        ) {
            out.add(cls.name)
            cls = cls.superclass
            hops++
        }
    }

    private fun collectAncestorContext(
        seekBar: AbsSeekBar,
        root: FrameLayout,
        outClasses: ArrayList<String>,
        outIds: ArrayList<String>
    ): Boolean {
        outClasses.clear()
        outIds.clear()
        val directParent = seekBar.parent as? ViewGroup
        val hasCompactIconHudParent = isCompactIconSiblingHudParent(directParent, seekBar)
        var cur: View? = directParent
        var hops = 0
        while (cur != null && cur !== root && hops < MAX_ANCESTOR_CHECK_HOPS) {
            outClasses.add(cur.javaClass.name)
            resolveResourceEntryName(cur)?.let { outIds.add(it) }
            cur = cur.parent as? View
            hops++
        }
        return hasCompactIconHudParent
    }

    private fun isCompactIconSiblingHudParent(parent: ViewGroup?, seekBar: AbsSeekBar): Boolean {
        if (parent == null) return false
        var visibleSiblings = 0
        var hasImageSibling = false
        var hasOtherSibling = false
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i) ?: continue
            if (child === seekBar || child.visibility == View.GONE) continue
            visibleSiblings++
            if (child is ImageView) {
                hasImageSibling = true
            } else {
                hasOtherSibling = true
            }
        }
        return visibleSiblings == 1 && hasImageSibling && !hasOtherSibling
    }

    private fun resolveCachedResourceEntryName(seekBar: AbsSeekBar, identity: Int): String? {
        val viewId = seekBar.id
        if (identity == cachedEntryIdentity && viewId == cachedEntryViewId) {
            return cachedEntryName
        }
        val resolved = resolveResourceEntryName(seekBar)
        cachedEntryIdentity = identity
        cachedEntryViewId = viewId
        cachedEntryName = resolved
        return resolved
    }

    private fun resolveResourceEntryName(view: View): String? {
        val id = view.id
        if (id == View.NO_ID) return null
        return runCatching { view.resources.getResourceEntryName(id) }.getOrNull()
    }

    private fun computeEffectiveAlpha(view: View, stopAt: View): Float {
        var alpha = 1f
        var cur: View? = view
        var hops = 0
        while (cur != null && hops < MAX_SCAN_DEPTH + 4) {
            if (cur.visibility != View.VISIBLE) return 0f
            alpha *= cur.alpha
            if (alpha < MIN_VISIBLE_ALPHA) return 0f
            if (cur === stopAt) break
            cur = cur.parent as? View
            hops++
        }
        return alpha
    }

    private fun resolveTrackVerticalBounds(seekBar: AbsSeekBar, density: Float) {
        val minBand = (if (isStory) 2.2f else 2.6f) * density
        val maxBand = (if (isStory) 4.8f else 6.0f) * density
        val contentH = (seekBar.height - seekBar.paddingTop - seekBar.paddingBottom).coerceAtLeast(1)
        val pdBounds = seekBar.progressDrawable?.bounds
        val thumbBounds = seekBar.thumb?.bounds

        val exactBounds = pdBounds?.takeIf { it.width() > 0 && it.height() in 1..contentH }
        val centerY = when {
            exactBounds != null -> seekBar.paddingTop + exactBounds.exactCenterY()
            thumbBounds != null && thumbBounds.height() in 1 until seekBar.height -> {
                val thumbCenter = seekBar.paddingTop + thumbBounds.exactCenterY()
                if (thumbCenter in 0f..seekBar.height.toFloat()) thumbCenter
                else seekBar.paddingTop + contentH * 0.5f
            }
            else -> seekBar.paddingTop + contentH * 0.5f
        }
        val rawHeight = if (exactBounds != null && exactBounds.height() in 1..(maxBand * 2f).roundToInt()) {
            exactBounds.height().toFloat()
        } else {
            minBand
        }
        val bandHeight = rawHeight.coerceIn(minBand, maxBand)
        val half = bandHeight * 0.5f
        resolvedTrackTop = (centerY - half).coerceAtLeast(0f)
        resolvedTrackBottom = (centerY + half).coerceAtMost(seekBar.height.toFloat())
    }

    private fun hideMarkerHostOnly(keepOverlayTopPx: Int? = null) {
        markerHostRef.get()?.let { host ->
            if (host.visibility != View.GONE) host.visibility = View.GONE
        }
        reportOverlayTop(keepOverlayTopPx)
    }

    private fun reportOverlayTop(topPx: Int?) {
        if (lastReportedOverlayTopPx == topPx) return
        lastReportedOverlayTopPx = topPx
        onActiveOverlayTopChanged?.invoke(topPx)
    }

    private fun findDirectChildBranchIndex(root: FrameLayout, target: View): Int {
        var cur: View? = target
        var hops = 0
        while (cur != null && hops < MAX_SCAN_DEPTH + 4) {
            val parent = cur.parent as? View ?: return -1
            if (parent === root) {
                return root.indexOfChild(cur)
            }
            cur = parent
            hops++
        }
        return -1
    }

    private fun ensureMarkerHost(root: FrameLayout, seekBar: AbsSeekBar): FrameLayout {
        val branchIndex = findDirectChildBranchIndex(root, seekBar)
        val existing = markerHostRef.get()
        if (existing != null && existing.parent === root) {
            if (branchIndex >= 0) {
                val currentIndex = root.indexOfChild(existing)
                if (currentIndex != branchIndex + 1) {
                    // 横竖屏切换或宿主新增全屏容器时，将标记层紧贴于活跃播放器分支之上，
                    // 同时不越过后续弹出的全局弹窗或撤销提示条。
                    root.removeView(existing)
                    val refreshedBranch = findDirectChildBranchIndex(root, seekBar)
                    val insertAt = if (refreshedBranch >= 0) {
                        (refreshedBranch + 1).coerceIn(0, root.childCount)
                    } else {
                        root.childCount
                    }
                    root.addView(existing, insertAt)
                }
            }
            return existing
        }
        removeMarkerHost()
        val host = FrameLayout(root.context).apply {
            clipChildren = false
            clipToPadding = false
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val insertAt = if (branchIndex >= 0) (branchIndex + 1).coerceIn(0, root.childCount) else root.childCount
        root.addView(
            host,
            insertAt,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        markerHostRef = WeakReference(host)
        return host
    }

    private fun updateMarkers(
        root: FrameLayout,
        seekBar: AbsSeekBar,
        spans: List<SponsorSeekBarLayoutPolicy.SegmentSpan>,
        seekRelX: Int,
        seekRelY: Int,
        trackLeftInSeek: Float,
        trackRightInSeek: Float,
        trackTopInSeek: Float,
        trackBottomInSeek: Float,
        insetLeft: Int,
        insetTop: Int,
        insetRight: Int,
        insetBottom: Int,
        isRtl: Boolean,
        effectiveAlpha: Float,
        density: Float
    ) {
        val msg = messages ?: return
        val isLandscape = root.width > root.height
        val metrics = SponsorSeekBarLayoutPolicy.resolveMarkerMetrics(
            trackWidthPx = trackRightInSeek - trackLeftInSeek,
            density = density,
            isStory = isStory,
            isLandscape = isLandscape
        )

        val markers = SponsorSeekBarLayoutPolicy.computeMarkers(
            spans = spans,
            trackLeftPx = trackLeftInSeek,
            trackRightPx = trackRightInSeek,
            chipWidthPx = metrics.chipWidthPx,
            minGapPx = metrics.minGapPx,
            durationMs = durationMs,
            isRtl = isRtl,
            tailGuardMs = tailGuardMs,
            maxSegments = metrics.maxSegments
        )
        if (markers.isEmpty()) {
            hideMarkerHostOnly()
            return
        }

        val host = ensureMarkerHost(root, seekBar)
        host.visibility = View.VISIBLE
        host.alpha = if (isStory) effectiveAlpha * STORY_MARKER_ALPHA else effectiveAlpha

        val edgePadPx = 4f * density
        val safeLeftPx = insetLeft.toFloat() + edgePadPx
        val safeRightPx = (root.width - insetRight).toFloat() - edgePadPx
        val safeTopPx = insetTop.toFloat()
        val safeBottomPx = (root.height - insetBottom).toFloat()
        val vertical = SponsorSeekBarLayoutPolicy.resolveMarkerVerticalTop(
            trackTopInRoot = seekRelY + trackTopInSeek,
            trackBottomInRoot = seekRelY + trackBottomInSeek,
            chipHeightPx = metrics.chipHeightPx,
            gapToTrackPx = metrics.gapToTrackPx,
            safeTopPx = safeTopPx,
            safeBottomPx = safeBottomPx,
            density = density
        )
        val markerTopPx = vertical.topPx.roundToInt()
        val chipWInt = metrics.chipWidthPx.roundToInt()
        val chipHInt = metrics.chipHeightPx.roundToInt()
        reportOverlayTop(minOf((seekRelY + trackTopInSeek).roundToInt(), markerTopPx))

        // 复用或按需补充标记子 View，避免重排时反复销毁重建
        while (host.childCount < markers.size) {
            host.addView(createMarkerChip(root.context))
        }
        for (index in markers.indices) {
            val placement = markers[index]
            val chip = host.getChildAt(index)
            bindMarkerChip(
                chip = chip,
                placement = placement,
                msg = msg,
                seekRelX = seekRelX,
                safeLeftPx = safeLeftPx,
                safeRightPx = safeRightPx,
                rootWidth = root.width,
                rootHeight = root.height,
                markerTopPx = markerTopPx,
                chipWidthPx = chipWInt,
                chipHeightPx = chipHInt,
                metrics = metrics,
                placeBelow = vertical.placeBelow,
                density = density
            )
            chip.visibility = View.VISIBLE
        }
        for (index in markers.size until host.childCount) {
            host.getChildAt(index).visibility = View.GONE
        }
    }

    private fun createMarkerChip(context: Context): View = View(context).apply {
        isClickable = true
        isFocusable = true
        setOnClickListener { view ->
            HostThreadGuard.run("sponsorblock.marker.click") {
                val target = view.tag as? MarkerClickTarget ?: return@run
                onMarkerClick(target.range, target.isStart, target.targetMs)
            }
        }
    }

    private fun bindMarkerChip(
        chip: View,
        placement: SponsorSeekBarLayoutPolicy.MarkerPlacement,
        msg: InjectedUiMessages,
        seekRelX: Int,
        safeLeftPx: Float,
        safeRightPx: Float,
        rootWidth: Int,
        rootHeight: Int,
        markerTopPx: Int,
        chipWidthPx: Int,
        chipHeightPx: Int,
        metrics: SponsorSeekBarLayoutPolicy.MarkerMetrics,
        placeBelow: Boolean,
        density: Float
    ) {
        val isStart = placement.kind == SponsorSeekBarLayoutPolicy.MarkerKind.START
        val fallbackLabel = if (isStart) msg.sponsorMarkerStart else msg.sponsorMarkerEnd
        val timeText = SponsorSeekBarLayoutPolicy.formatTimestamp(placement.targetMs)
        val descTemplate = if (isStart) msg.sponsorMarkerStartDesc else msg.sponsorMarkerEndDesc
        chip.contentDescription = runCatching { String.format(descTemplate, timeText) }.getOrDefault(fallbackLabel)

        val visualLeftInRoot = SponsorSeekBarLayoutPolicy.clampMarkerLeft(
            centerInRootPx = seekRelX + placement.centerXPx,
            chipWidthPx = chipWidthPx.toFloat(),
            safeLeftPx = safeLeftPx,
            safeRightPx = safeRightPx
        ).roundToInt()

        // 透明外延点击热区：仅扩大可点击边界而不改变视觉胶囊的实际位置和尺寸。
        val padH = metrics.touchPadHorizontalPx.roundToInt().coerceAtLeast(0)
        val padTopReq = (if (placeBelow) metrics.touchPadInnerPx else metrics.touchPadOuterPx).roundToInt().coerceAtLeast(0)
        val padBottomReq = (if (placeBelow) metrics.touchPadOuterPx else metrics.touchPadInnerPx).roundToInt().coerceAtLeast(0)

        val viewLeft = (visualLeftInRoot - padH).coerceAtLeast(0)
        val viewRight = (visualLeftInRoot + chipWidthPx + padH).coerceAtMost(rootWidth)
        val viewTop = (markerTopPx - padTopReq).coerceAtLeast(0)
        val viewBottom = (markerTopPx + chipHeightPx + padBottomReq).coerceAtMost(rootHeight)

        val viewW = (viewRight - viewLeft).coerceAtLeast(chipWidthPx)
        val viewH = (viewBottom - viewTop).coerceAtLeast(chipHeightPx)
        val insetL = (visualLeftInRoot - viewLeft).toFloat().coerceAtLeast(0f)
        val insetT = (markerTopPx - viewTop).toFloat().coerceAtLeast(0f)
        val insetR = (viewW - insetL - chipWidthPx).coerceAtLeast(0f)
        val insetB = (viewH - insetT - chipHeightPx).coerceAtLeast(0f)
        val pointerXInView = (seekRelX + placement.anchorXPx) - viewLeft

        val rippleColor = ColorStateList.valueOf(if (isStart) COLOR_RIPPLE_START else COLOR_RIPPLE_END)
        val existingRipple = chip.background as? RippleDrawable
        val existingBg = existingRipple?.getDrawable(0) as? MarkerChipDrawable
        val existingMask = existingRipple?.getDrawable(1) as? MarkerRippleMaskDrawable
        if (existingRipple != null && existingBg != null && existingMask != null) {
            existingRipple.setColor(rippleColor)
            existingBg.configure(
                isStart = isStart,
                pointerXInView = pointerXInView,
                pointerOnTop = placeBelow,
                insetLeft = insetL,
                insetTop = insetT,
                insetRight = insetR,
                insetBottom = insetB,
                pointerHeightPx = metrics.pointerHeightPx,
                density = density
            )
            existingMask.configure(
                pointerOnTop = placeBelow,
                insetLeft = insetL,
                insetTop = insetT,
                insetRight = insetR,
                insetBottom = insetB,
                pointerHeightPx = metrics.pointerHeightPx,
                density = density
            )
            chip.invalidate()
        } else {
            val content = MarkerChipDrawable().apply {
                configure(
                    isStart = isStart,
                    pointerXInView = pointerXInView,
                    pointerOnTop = placeBelow,
                    insetLeft = insetL,
                    insetTop = insetT,
                    insetRight = insetR,
                    insetBottom = insetB,
                    pointerHeightPx = metrics.pointerHeightPx,
                    density = density
                )
            }
            val mask = MarkerRippleMaskDrawable().apply {
                configure(
                    pointerOnTop = placeBelow,
                    insetLeft = insetL,
                    insetTop = insetT,
                    insetRight = insetR,
                    insetBottom = insetB,
                    pointerHeightPx = metrics.pointerHeightPx,
                    density = density
                )
            }
            chip.background = RippleDrawable(rippleColor, content, mask)
        }

        val lp = (chip.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(viewW, viewH, Gravity.TOP or Gravity.START)
        if (lp.width != viewW || lp.height != viewH ||
            lp.leftMargin != viewLeft || lp.topMargin != viewTop
        ) {
            lp.width = viewW
            lp.height = viewH
            lp.gravity = Gravity.TOP or Gravity.START
            lp.leftMargin = viewLeft
            lp.topMargin = viewTop
            chip.layoutParams = lp
        }

        val currentTarget = chip.tag as? MarkerClickTarget
        if (currentTarget == null ||
            currentTarget.range != placement.range ||
            currentTarget.isStart != isStart ||
            currentTarget.targetMs != placement.targetMs
        ) {
            chip.tag = MarkerClickTarget(placement.range, isStart, placement.targetMs)
        }
    }

    /** 直接附着于 `seekBar.overlay` 的商单片段高亮带 + 起止边界刻度线。 */
    private class SegmentHighlightDrawable(private val isStory: Boolean) : Drawable() {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_BAND_FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = COLOR_BAND_STROKE
        }
        private val startTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_START_TICK
        }
        private val endTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_END_TICK
        }
        private val bandRect = RectF()
        private val tickRect = RectF()

        private var spans: List<SponsorSeekBarLayoutPolicy.SegmentSpan> = emptyList()
        private var trackTop = 0f
        private var trackBottom = 0f
        private var density = 1f
        private var isRtl = false

        fun clearSpans() {
            if (spans.isEmpty()) return
            spans = emptyList()
            invalidateSelf()
        }

        fun update(
            newSpans: List<SponsorSeekBarLayoutPolicy.SegmentSpan>,
            top: Float,
            bottom: Float,
            width: Int,
            height: Int,
            newDensity: Float,
            rtl: Boolean
        ) {
            spans = newSpans
            trackTop = top
            trackBottom = bottom
            density = newDensity
            isRtl = rtl
            strokePaint.strokeWidth = 0.5f * newDensity
            setBounds(0, 0, width, height)
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            if (spans.isEmpty() || trackBottom <= trackTop) return
            val radius = (trackBottom - trackTop) * 0.5f
            val tickWidth = (if (isStory) 1.2f else 1.4f) * density
            val tickHalfW = tickWidth * 0.5f
            val tickOverhang = (if (isStory) 1.0f else 1.2f) * density
            val tickTop = (trackTop - tickOverhang).coerceAtLeast(0f)
            val tickBottom = (trackBottom + tickOverhang).coerceAtMost(bounds.height().toFloat())

            for (idx in spans.indices) {
                val span = spans[idx]
                bandRect.set(span.leftPx, trackTop, span.rightPx, trackBottom)
                canvas.drawRoundRect(bandRect, radius, radius, fillPaint)
                if (span.rightPx - span.leftPx >= 3f * density) {
                    canvas.drawRoundRect(bandRect, radius, radius, strokePaint)
                }
                val startX = if (isRtl) span.rightPx else span.leftPx
                val endX = if (isRtl) span.leftPx else span.rightPx
                // 起点暖浅金刻度
                tickRect.set(startX - tickHalfW, tickTop, startX + tickHalfW, tickBottom)
                canvas.drawRoundRect(tickRect, tickHalfW, tickHalfW, startTickPaint)
                // 终点 B 站粉刻度
                tickRect.set(endX - tickHalfW, tickTop, endX + tickHalfW, tickBottom)
                canvas.drawRoundRect(tickRect, tickHalfW, tickHalfW, endTickPaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = (alpha * 0xE0) / 255
            strokePaint.alpha = (alpha * 0x6B) / 255
            startTickPaint.alpha = alpha
            endTickPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            strokePaint.colorFilter = colorFilter
            startTickPaint.colorFilter = colorFilter
            endTickPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /**
     * B 站风格极简暗夜微胶囊 + 纯 Canvas 抗锯齿矢量图标 Drawable：
     * - 视觉只绘于透明触摸热区内部，避免文字缩放与 ROM Emoji 劫持；
     * - 起点绘制暖浅金圆角实心播放三角；终点绘制 B 站品牌粉圆角「快进到尾」(`▸|`)。
     */
    private class MarkerChipDrawable : Drawable() {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val iconTriPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val iconBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val pillRect = RectF()
        private val barRect = RectF()
        private val pointerPath = Path()
        private val iconPath = Path()

        private var isStart = true
        private var pointerXInView = 0f
        private var pointerOnTop = false
        private var insetLeft = 0f
        private var insetTop = 0f
        private var insetRight = 0f
        private var insetBottom = 0f
        private var pointerHeightPx = 0f
        private var density = 1f
        private var cachedEffectDensity = -1f

        fun configure(
            isStart: Boolean,
            pointerXInView: Float,
            pointerOnTop: Boolean,
            insetLeft: Float,
            insetTop: Float,
            insetRight: Float,
            insetBottom: Float,
            pointerHeightPx: Float,
            density: Float
        ) {
            this.isStart = isStart
            fillPaint.color = COLOR_CHIP_BG
            borderPaint.color = if (isStart) COLOR_START_BORDER else COLOR_END_BORDER
            borderPaint.strokeWidth = (if (isStart) 0.75f else 0.85f) * density
            val iconColor = if (isStart) COLOR_START_ICON else COLOR_END_ICON
            iconTriPaint.color = iconColor
            iconBarPaint.color = iconColor
            if (cachedEffectDensity != density) {
                cachedEffectDensity = density
                iconTriPaint.pathEffect = CornerPathEffect(0.65f * density)
            }
            this.pointerXInView = pointerXInView
            this.pointerOnTop = pointerOnTop
            this.insetLeft = insetLeft
            this.insetTop = insetTop
            this.insetRight = insetRight
            this.insetBottom = insetBottom
            this.pointerHeightPx = pointerHeightPx
            this.density = density
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            val viewW = bounds.width().toFloat()
            val viewH = bounds.height().toFloat()
            val vLeft = insetLeft
            val vTop = insetTop
            val vRight = viewW - insetRight
            val vBottom = viewH - insetBottom
            val w = vRight - vLeft
            val h = vBottom - vTop
            if (w <= 0f || h <= 0f) return

            val strokeInset = borderPaint.strokeWidth * 0.5f
            val pointerH = pointerHeightPx.coerceIn(1.2f * density, h * 0.35f)
            val pointerHalfW = 1.9f * density
            val bodyTop = if (pointerOnTop) vTop + pointerH else vTop + strokeInset
            val bodyBottom = if (pointerOnTop) vBottom - strokeInset else vBottom - pointerH
            val bodyH = bodyBottom - bodyTop
            if (bodyH <= 0f) return

            val radius = (4.0f * density).coerceAtMost(bodyH * 0.45f)
            pillRect.set(vLeft + strokeInset, bodyTop, vRight - strokeInset, bodyBottom)
            canvas.drawRoundRect(pillRect, radius, radius, fillPaint)
            canvas.drawRoundRect(pillRect, radius, radius, borderPaint)

            val safeMargin = (radius * 0.65f + pointerHalfW).coerceAtMost(w * 0.45f)
            val tipX = pointerXInView.coerceIn(vLeft + safeMargin, (vRight - safeMargin).coerceAtLeast(vLeft + safeMargin))
            pointerPath.reset()
            if (pointerOnTop) {
                pointerPath.moveTo(tipX, vTop + strokeInset)
                pointerPath.lineTo(tipX - pointerHalfW, bodyTop + strokeInset)
                pointerPath.lineTo(tipX + pointerHalfW, bodyTop + strokeInset)
            } else {
                pointerPath.moveTo(tipX, vBottom - strokeInset)
                pointerPath.lineTo(tipX - pointerHalfW, bodyBottom - strokeInset)
                pointerPath.lineTo(tipX + pointerHalfW, bodyBottom - strokeInset)
            }
            pointerPath.close()
            canvas.drawPath(pointerPath, fillPaint)

            // 仅描指针两条斜边（不封底边），与微胶囊平滑衔接
            pointerPath.reset()
            if (pointerOnTop) {
                pointerPath.moveTo(tipX - pointerHalfW, bodyTop)
                pointerPath.lineTo(tipX, vTop + strokeInset)
                pointerPath.lineTo(tipX + pointerHalfW, bodyTop)
            } else {
                pointerPath.moveTo(tipX - pointerHalfW, bodyBottom)
                pointerPath.lineTo(tipX, vBottom - strokeInset)
                pointerPath.lineTo(tipX + pointerHalfW, bodyBottom)
            }
            canvas.drawPath(pointerPath, borderPaint)

            // 胶囊内部纯矢量图标（光学居中）
            val cx = (vLeft + vRight) * 0.5f
            val cy = (bodyTop + bodyBottom) * 0.5f
            if (isStart) {
                // 起点：圆角播放小三角（光学重心右偏 0.35dp）
                val iconH = (bodyH * 0.52f).coerceAtLeast(4.5f * density)
                val iconW = iconH * 0.86f
                val triLeft = cx - iconW * 0.5f + 0.35f * density
                iconPath.reset()
                iconPath.moveTo(triLeft, cy - iconH * 0.5f)
                iconPath.lineTo(triLeft + iconW, cy)
                iconPath.lineTo(triLeft, cy + iconH * 0.5f)
                iconPath.close()
                canvas.drawPath(iconPath, iconTriPaint)
            } else {
                // 终点：B 站风格圆角快进到尾 `▸|`（圆角三角 + 圆头细竖杠）
                val iconH = (bodyH * 0.48f).coerceAtLeast(4.4f * density)
                val triW = iconH * 0.78f
                val gap = 0.85f * density
                val barW = 1.25f * density
                val totalW = triW + gap + barW
                val startX = cx - totalW * 0.5f
                iconPath.reset()
                iconPath.moveTo(startX, cy - iconH * 0.5f)
                iconPath.lineTo(startX + triW, cy)
                iconPath.lineTo(startX, cy + iconH * 0.5f)
                iconPath.close()
                canvas.drawPath(iconPath, iconTriPaint)

                val barLeft = startX + triW + gap
                barRect.set(barLeft, cy - iconH * 0.48f, barLeft + barW, cy + iconH * 0.48f)
                canvas.drawRoundRect(barRect, barW * 0.5f, barW * 0.5f, iconBarPaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = (alpha * 0xD4) / 255
            borderPaint.alpha = alpha
            iconTriPaint.alpha = alpha
            iconBarPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            borderPaint.colorFilter = colorFilter
            iconTriPaint.colorFilter = colorFilter
            iconBarPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /** 将按压水波纹裁剪在视觉小胶囊范围内，避免露出外圈透明扩展点击热区。 */
    private class MarkerRippleMaskDrawable : Drawable() {
        private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        private val rect = RectF()
        private var pointerOnTop = false
        private var insetLeft = 0f
        private var insetTop = 0f
        private var insetRight = 0f
        private var insetBottom = 0f
        private var pointerHeightPx = 0f
        private var density = 1f

        fun configure(
            pointerOnTop: Boolean,
            insetLeft: Float,
            insetTop: Float,
            insetRight: Float,
            insetBottom: Float,
            pointerHeightPx: Float,
            density: Float
        ) {
            this.pointerOnTop = pointerOnTop
            this.insetLeft = insetLeft
            this.insetTop = insetTop
            this.insetRight = insetRight
            this.insetBottom = insetBottom
            this.pointerHeightPx = pointerHeightPx
            this.density = density
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            val viewW = bounds.width().toFloat()
            val viewH = bounds.height().toFloat()
            val vLeft = insetLeft
            val vTop = insetTop
            val vRight = viewW - insetRight
            val vBottom = viewH - insetBottom
            val h = vBottom - vTop
            if (vRight <= vLeft || h <= 0f) return
            val pointerH = pointerHeightPx.coerceIn(1.2f * density, h * 0.35f)
            val bodyTop = if (pointerOnTop) vTop + pointerH else vTop
            val bodyBottom = if (pointerOnTop) vBottom else vBottom - pointerH
            val bodyH = bodyBottom - bodyTop
            if (bodyH <= 0f) return
            val radius = (4.0f * density).coerceAtMost(bodyH * 0.45f)
            rect.set(vLeft, bodyTop, vRight, bodyBottom)
            canvas.drawRoundRect(rect, radius, radius, maskPaint)
        }

        override fun setAlpha(alpha: Int) {
            maskPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            maskPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private fun isSkippableListContainer(view: ViewGroup): Boolean {
        val simpleName = view.javaClass.simpleName
        return simpleName.contains("RecyclerView") && !simpleName.contains("ViewPager")
    }

    private companion object {
        private const val MIN_VISIBLE_ALPHA = 0.15f
        private const val STORY_MARKER_ALPHA = 0.90f
        private const val SCAN_THROTTLE_MS = 250L
        private const val MAX_SCAN_NODES = 960
        private const val MAX_SCAN_DEPTH = 26
        private const val MAX_CLASS_HIERARCHY_HOPS = 8
        private const val MAX_ANCESTOR_CHECK_HOPS = 6

        // B 站暖金商单轨道高亮 + 哔哩粉终点强调，与原粉/灰轨清晰区分且视觉统一
        private const val COLOR_BAND_FILL = 0xE0FFB838.toInt()
        private const val COLOR_BAND_STROKE = 0x6BFFE094.toInt()
        private const val COLOR_START_TICK = 0xFFFFD580.toInt()
        private const val COLOR_END_TICK = 0xFFFB7299.toInt()

        // B 站暗夜微胶囊极简起止标配色
        private const val COLOR_CHIP_BG = 0xD418191C.toInt()
        private const val COLOR_START_BORDER = 0x42FFFFFF
        private const val COLOR_START_ICON = 0xFFFFD580.toInt()
        private const val COLOR_END_BORDER = 0xA6FB7299.toInt()
        private const val COLOR_END_ICON = 0xFFFB7299.toInt()

        private const val COLOR_RIPPLE_START = 0x33FFFFFF
        private const val COLOR_RIPPLE_END = 0x44FB7299
    }
}

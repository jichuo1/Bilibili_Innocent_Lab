package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.AbsSeekBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.InjectedUiMessages
import io.github.jichuo1.meguviz.android.extensions.removeSelf
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/**
 * 商单进度条高亮与可点击起止跳转标记覆盖层。
 *
 * 采用双层分离方案：
 * 1. **轨道高亮层（`seekBar.overlay`）**：直接叠加在宿主 SeekBar 的 `ViewOverlay` 上绘制半透明翠绿胶囊高亮带
 *    与起止刻度竖线。不替换宿主 `progressDrawable` / `PlayerSeekWidget3` 自定义轨道 / 高能曲线，
 *    且天然与控制栏的淡入淡出 (`alpha`)、平移、裁剪及旋转同帧同步。
 * 2. **可点击起止标记层（`root` 顶部锚定轻量胶囊）**：仅在视频存在有效商单且当前 SeekBar 可见时激活；
 *    紧贴进度条上方渲染带精确指向针的「▸起 / 终⏭」点击标签，不拦截进度条自身拖动与空白区手势，
 *    控制栏隐藏时立即切为 `View.GONE`。
 *
 * 所有宿主线程回调均经 [HostThreadGuard] 隔离，预绘制回调故障开放返回 `true`，不强持有宿主 View。
 */
internal class SponsorSeekBarOverlay(
    root: FrameLayout,
    private val isStory: Boolean = false,
    private val tailGuardMs: Long = 0L,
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

    private var ranges: List<SponsorPlaybackPolicy.Range> = emptyList()
    private var durationMs: Long = 0L
    private var messages: InjectedUiMessages? = null
    private var rangesGeneration: Int = 0

    private var preDrawListener: ViewTreeObserver.OnPreDrawListener? = null
    private var preDrawAttached = false
    private var lastScanUptimeMs = 0L
    private var hadVisibleSeekBarLastFrame = false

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
        val entryName = resolveResourceEntryName(seekBar)
        val showMarkers = SponsorSeekBarLayoutPolicy.shouldShowInteractiveMarkers(
            heightPx = h,
            density = density,
            isEnabled = seekBar.isEnabled,
            isPressed = seekBar.isPressed,
            resourceEntryName = entryName
        )
        val alphaBucket = (effectiveAlpha * 50f).roundToInt().coerceIn(0, 50)
        val identity = System.identityHashCode(seekBar)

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

        // 2. 更新可点击起止跳转标记（拖动预览期/常驻底部细条/禁用态仅保留高亮带，不遮挡缩略图或字幕）
        if (!showMarkers) {
            hideMarkerHostOnly()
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
        if (!forceScan && !rootStructureChanged && current != null && isSeekBarCurrentlyVisible(current, root)) {
            hadVisibleSeekBarLastFrame = true
            return current
        }
        val justBecameHidden = hadVisibleSeekBarLastFrame
        hadVisibleSeekBarLastFrame = false
        val now = SystemClock.uptimeMillis()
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
            }
            hadVisibleSeekBarLastFrame = true
            return found
        }
        if (current != null && !current.isAttachedToWindow) {
            detachHighlightFromCurrentSeekBar()
            lastSeekBarIdentity = 0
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

        while (scanStack.isNotEmpty() && visited < MAX_SCAN_NODES) {
            val lastIdx = scanStack.size - 1
            val view = scanStack.removeAt(lastIdx)
            val depth = scanDepth.removeAt(lastIdx)
            visited++
            if (view.visibility != View.VISIBLE || view.alpha < MIN_VISIBLE_ALPHA) continue

            if (view is AbsSeekBar && view.isAttachedToWindow && view.isShown && view.width > 0 && view.height > 0) {
                view.getLocationInWindow(seekLoc)
                val relX = seekLoc[0] - rootLoc[0]
                val relY = seekLoc[1] - rootLoc[1]
                if (SponsorSeekBarLayoutPolicy.isRectIntersectingViewport(relX, relY, view.width, view.height, rootW, rootH) &&
                    computeEffectiveAlpha(view, root) >= MIN_VISIBLE_ALPHA
                ) {
                    val entryName = resolveResourceEntryName(view)
                    val priority = SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(
                        className = view.javaClass.name,
                        resourceEntryName = entryName,
                        heightPx = view.height,
                        density = density,
                        isEnabled = view.isEnabled
                    )
                    if (priority >= 0 && (priority > bestPriority || (priority == bestPriority && view.width > bestWidth))) {
                        best = view
                        bestPriority = priority
                        bestWidth = view.width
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
        scanStack.clear()
        scanDepth.clear()
        return best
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
        val minBand = (if (isStory) 2.5f else 3.0f) * density
        val maxBand = (if (isStory) 6.0f else 8.5f) * density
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

    private fun hideMarkerHostOnly() {
        markerHostRef.get()?.let { host ->
            if (host.visibility != View.GONE) host.visibility = View.GONE
        }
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

        // 复用或按需补充标记子 View，避免重排时反复销毁重建
        while (host.childCount < markers.size) {
            host.addView(createMarkerChip(root.context, metrics.textSizeDp))
        }
        for (index in markers.indices) {
            val placement = markers[index]
            val chip = host.getChildAt(index) as TextView
            bindMarkerChip(
                chip = chip,
                placement = placement,
                msg = msg,
                seekRelX = seekRelX,
                safeLeftPx = safeLeftPx,
                safeRightPx = safeRightPx,
                markerTopPx = markerTopPx,
                chipWidthPx = chipWInt,
                chipHeightPx = chipHInt,
                textSizeDp = metrics.textSizeDp,
                placeBelow = vertical.placeBelow,
                density = density
            )
            chip.visibility = View.VISIBLE
        }
        for (index in markers.size until host.childCount) {
            host.getChildAt(index).visibility = View.GONE
        }
    }

    private fun createMarkerChip(context: Context, textSizeDp: Float): TextView = TextView(context).apply {
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, textSizeDp)
        typeface = Typeface.DEFAULT_BOLD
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
        chip: TextView,
        placement: SponsorSeekBarLayoutPolicy.MarkerPlacement,
        msg: InjectedUiMessages,
        seekRelX: Int,
        safeLeftPx: Float,
        safeRightPx: Float,
        markerTopPx: Int,
        chipWidthPx: Int,
        chipHeightPx: Int,
        textSizeDp: Float,
        placeBelow: Boolean,
        density: Float
    ) {
        val isStart = placement.kind == SponsorSeekBarLayoutPolicy.MarkerKind.START
        val label = if (isStart) msg.sponsorMarkerStart else msg.sponsorMarkerEnd
        if (chip.text != label) chip.text = label
        chip.setTextColor(if (isStart) COLOR_START_TEXT else COLOR_END_TEXT)
        val expectedTextPx = textSizeDp * density
        if (!SponsorSeekBarLayoutPolicy.almostEqual(chip.textSize, expectedTextPx)) {
            chip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, textSizeDp)
        }

        val timeText = SponsorSeekBarLayoutPolicy.formatTimestamp(placement.targetMs)
        val descTemplate = if (isStart) msg.sponsorMarkerStartDesc else msg.sponsorMarkerEndDesc
        chip.contentDescription = runCatching { String.format(descTemplate, timeText) }.getOrDefault(label)

        val leftInRoot = SponsorSeekBarLayoutPolicy.clampMarkerLeft(
            centerInRootPx = seekRelX + placement.centerXPx,
            chipWidthPx = chipWidthPx.toFloat(),
            safeLeftPx = safeLeftPx,
            safeRightPx = safeRightPx
        ).roundToInt()
        val pointerOffsetInChip = (seekRelX + placement.anchorXPx) - leftInRoot

        val pointerPx = (3.5f * density).roundToInt()
        val padTop = if (placeBelow) pointerPx else 0
        val padBottom = if (placeBelow) 0 else pointerPx
        if (chip.paddingTop != padTop || chip.paddingBottom != padBottom) {
            chip.setPadding(0, padTop, 0, padBottom)
        }

        val existingBg = (chip.background as? RippleDrawable)?.getDrawable(0) as? MarkerChipDrawable
        if (existingBg != null) {
            existingBg.configure(
                isStart = isStart,
                pointerX = pointerOffsetInChip,
                pointerOnTop = placeBelow,
                density = density
            )
            chip.invalidate()
        } else {
            val content = MarkerChipDrawable().apply {
                configure(
                    isStart = isStart,
                    pointerX = pointerOffsetInChip,
                    pointerOnTop = placeBelow,
                    density = density
                )
            }
            chip.background = RippleDrawable(
                ColorStateList.valueOf(COLOR_RIPPLE),
                content,
                null
            )
        }

        val lp = (chip.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(chipWidthPx, chipHeightPx, Gravity.TOP or Gravity.START)
        if (lp.width != chipWidthPx || lp.height != chipHeightPx ||
            lp.leftMargin != leftInRoot || lp.topMargin != markerTopPx
        ) {
            lp.width = chipWidthPx
            lp.height = chipHeightPx
            lp.gravity = Gravity.TOP or Gravity.START
            lp.leftMargin = leftInRoot
            lp.topMargin = markerTopPx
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
            strokePaint.strokeWidth = 0.75f * newDensity
            setBounds(0, 0, width, height)
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            if (spans.isEmpty() || trackBottom <= trackTop) return
            val radius = (trackBottom - trackTop) * 0.5f
            val tickWidth = (if (isStory) 1.5f else 2.0f) * density
            val tickHalfW = tickWidth * 0.5f
            val tickOverhang = (if (isStory) 1.8f else 2.5f) * density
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
                // 起点高亮刻度
                tickRect.set(startX - tickHalfW, tickTop, startX + tickHalfW, tickBottom)
                canvas.drawRoundRect(tickRect, tickHalfW, tickHalfW, startTickPaint)
                // 终点高亮刻度
                tickRect.set(endX - tickHalfW, tickTop, endX + tickHalfW, tickBottom)
                canvas.drawRoundRect(tickRect, tickHalfW, tickHalfW, endTickPaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = (alpha * 0xD9) / 255
            strokePaint.alpha = (alpha * 0xB8) / 255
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

    /** 带精确时间指向小三角的圆角胶囊背景 Drawable。 */
    private class MarkerChipDrawable : Drawable() {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val pillRect = RectF()
        private val pointerPath = Path()

        private var pointerX = 0f
        private var pointerOnTop = false
        private var density = 1f

        fun configure(isStart: Boolean, pointerX: Float, pointerOnTop: Boolean, density: Float) {
            fillPaint.color = if (isStart) COLOR_START_FILL else COLOR_END_FILL
            borderPaint.color = if (isStart) COLOR_START_BORDER else COLOR_END_BORDER
            borderPaint.strokeWidth = 1f * density
            this.pointerX = pointerX
            this.pointerOnTop = pointerOnTop
            this.density = density
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val strokeInset = borderPaint.strokeWidth * 0.5f
            val pointerH = 3.5f * density
            val pointerHalfW = 3.2f * density
            val bodyTop = if (pointerOnTop) pointerH else strokeInset
            val bodyBottom = if (pointerOnTop) h - strokeInset else h - pointerH
            if (bodyBottom <= bodyTop) return

            val radius = (bodyBottom - bodyTop) * 0.5f
            pillRect.set(strokeInset, bodyTop, w - strokeInset, bodyBottom)
            canvas.drawRoundRect(pillRect, radius, radius, fillPaint)
            canvas.drawRoundRect(pillRect, radius, radius, borderPaint)

            val safeMargin = (radius * 0.7f + pointerHalfW).coerceAtMost(w * 0.5f)
            val tipX = pointerX.coerceIn(safeMargin, (w - safeMargin).coerceAtLeast(safeMargin))
            pointerPath.reset()
            if (pointerOnTop) {
                pointerPath.moveTo(tipX, strokeInset)
                pointerPath.lineTo(tipX - pointerHalfW, bodyTop + strokeInset)
                pointerPath.lineTo(tipX + pointerHalfW, bodyTop + strokeInset)
            } else {
                pointerPath.moveTo(tipX, h - strokeInset)
                pointerPath.lineTo(tipX - pointerHalfW, bodyBottom - strokeInset)
                pointerPath.lineTo(tipX + pointerHalfW, bodyBottom - strokeInset)
            }
            pointerPath.close()
            canvas.drawPath(pointerPath, fillPaint)
            // 仅描指针两条斜边（不封底边），在亮/暗视频背景下都与胶囊主体平滑衔接且清晰可见。
            pointerPath.reset()
            if (pointerOnTop) {
                pointerPath.moveTo(tipX - pointerHalfW, bodyTop)
                pointerPath.lineTo(tipX, strokeInset)
                pointerPath.lineTo(tipX + pointerHalfW, bodyTop)
            } else {
                pointerPath.moveTo(tipX - pointerHalfW, bodyBottom)
                pointerPath.lineTo(tipX, h - strokeInset)
                pointerPath.lineTo(tipX + pointerHalfW, bodyBottom)
            }
            canvas.drawPath(pointerPath, borderPaint)
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            borderPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            borderPaint.colorFilter = colorFilter
            invalidateSelf()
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
        private const val STORY_MARKER_ALPHA = 0.88f
        private const val SCAN_THROTTLE_MS = 250L
        private const val MAX_SCAN_NODES = 960
        private const val MAX_SCAN_DEPTH = 26

        // SponsorBlock 经典翠绿色系，与 B 站原生粉/白/灰轨道及高能曲线高区分度
        private const val COLOR_BAND_FILL = 0xD900D67D.toInt()
        private const val COLOR_BAND_STROKE = 0xB89CFFD2.toInt()
        private const val COLOR_START_TICK = 0xFF6BFFB8.toInt()
        private const val COLOR_END_TICK = 0xFF00E676.toInt()

        private const val COLOR_START_FILL = 0xE611261D.toInt()
        private const val COLOR_START_BORDER = 0xFF5EFFB3.toInt()
        private const val COLOR_START_TEXT = 0xFF7DFFC0.toInt()

        private const val COLOR_END_FILL = 0xEB00B86B.toInt()
        private const val COLOR_END_BORDER = 0xCCF0FFF7.toInt()
        private const val COLOR_END_TEXT = Color.WHITE

        private const val COLOR_RIPPLE = 0x44FFFFFF
    }
}

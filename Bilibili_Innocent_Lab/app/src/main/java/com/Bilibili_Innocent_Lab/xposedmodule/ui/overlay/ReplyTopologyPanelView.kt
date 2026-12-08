package com.Bilibili_Innocent_Lab.xposedmodule.ui.overlay

import com.lumen.coacervation.engine.motion.LumenEasing

import com.lumen.coacervation.engine.motion.LumenAnimator

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.overlays.HostOverlaySurfaces
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.replytopology.ReplyTopologyClipboardWrite
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.replytopology.ReplyTopologyExportText
import com.lumen.coacervation.engine.model.LumenPalette
import com.lumen.coacervation.engine.widget.LumenSlider
import com.lumen.coacervation.engine.widget.LumenSliderAppearance
import com.lumen.coacervation.engine.widget.LumenSliderOptions
import com.lumen.coacervation.engine.widget.LumenSliderRange
import com.lumen.coacervation.engine.widget.LumenSliderShape
import com.lumen.coacervation.engine.widget.LumenSliderSlideListener
import com.lumen.coacervation.engine.widget.LumenSliderValueFormatter
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 直接附加到 Activity content/decor 的小尺寸 View；它不是 Dialog、PopupWindow 或系统悬浮窗，
 * 因而不会进入自由复制窗口抑制会话，也不会拦截面板边界之外的宿主触摸。
 */
internal class ReplyTopologyPanelView(
    context: Context,
    val session: ReplyTopologyPanelSession,
    private val config: ReplyTopologyPanelConfig,
    private val theme: ReplyTopologyPanelTheme,
    listener: ReplyTopologyPanelListener,
    host: ReplyTopologyPanelHost
) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private val strings = config.strings
    private val surfaces = HostOverlaySurfaces(this, theme.backgroundColor, theme.strokeColor,
        Color.red(theme.backgroundColor) < 128)

    private val titleView = TextView(context)
    private val collapseView = TextView(context)
    private val closeView = TextView(context)
    private val opacityRow: View by lazy(LazyThreadSafetyMode.NONE) { createOpacityRow() }
    private val opacityLabel = TextView(context)
    private val opacitySeek = LumenSlider(context)
    private val statusView = TextView(context)
    private val retryView = actionChip(strings.retry)
    private val continueView = actionChip(strings.continueLoading)
    private val exportView = actionChip(strings.export)
    private val filterInput = EditText(context)
    private val keywordRow: View by lazy(LazyThreadSafetyMode.NONE) { createKeywordRow() }
    private val fullTreeView = actionChip(strings.completeTree)
    private val explorationHint = TextView(context)
    private val explorationRow: View by lazy(LazyThreadSafetyMode.NONE) { createExplorationRow() }
    private var fullTreeAvailable = false
    private var treeExplorer: ReplyTopologyTreeExplorer? = null
    private var parentViewportWidth = -1
    private var parentViewportHeight = -1
    private val lastParentInsets = Rect(-1, -1, -1, -1)
    private val recyclerView = RecyclerView(context)
    private val workflowAdapter = ReplyTopologyWorkflowAdapter(
        theme,
        strings,
        { rpid ->
            selectAndCenter(rpid)
            panelListener?.onNodeSelected(rpid)
        },
        { anchor, _, text -> panelListener?.onNodeFullTextRequested(anchor, text) },
        { rpid -> showTreeExplorer(rpid, path = true) }
    )
    private val trackDecoration = ReplyTopologyTrackDecoration(workflowAdapter, theme, density)
    private val keywordWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun afterTextChanged(s: Editable?) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            HostThreadGuard.run("reply_topology.keyword_change") {
                if (isReleased || exitTouchTransparent) return@run
                workflowAdapter.setKeywordQuery(s?.toString().orEmpty())
                updateExportAvailability()
                updateExplorationAvailability()
                recyclerView.invalidateItemDecorations()
            }
        }
    }

    private var panelListener: ReplyTopologyPanelListener? = listener
    private var hostRef = WeakReference(host)
    private var boundsParentRef: WeakReference<ViewGroup>? = null
    private var currentState = ReplyTopologyPanelState(ReplyTopologyPanelPhase.IDLE)
    private var currentOpacity = config.initialBackgroundOpacity
    private var initialPosition = config.initialPosition.normalized()
    private var positionInitialized = false

    /** 用户意图的折叠态；独立于任何流程状态，跨状态更新保持，直到用户再次展开或面板重建。 */
    private var userCollapsed = false

    /** 折叠前的展开高度；仅在折叠动作发生时从当前布局取样，避免跨迁移使用陈旧尺寸。 */
    private var expandedHeightPx = 0
    private var compactAnimator: ValueAnimator? = null
    private var compactAnimating = false
    private val compactInterpolator = LumenEasing.standardDecelerate()
    private val systemBarInsets = Rect()
    private val reusableMovementBounds = MovementBounds()

    /** 退出动画期间面板对触摸完全透明：DOWN 不再进入本子树，事件直接落到宿主页面
     *  （对齐自由复制气泡退出的"关闭即穿透"纪律）。仅主线程读写。 */
    private var exitTouchTransparent = false

    @Volatile
    var isReleased: Boolean = false
        private set

    private val viewConfig = android.view.ViewConfiguration.get(context)
    private val touchSlop = viewConfig.scaledTouchSlop
    private val minFlingVelocity = viewConfig.scaledMinimumFlingVelocity.toFloat()
    private val maxFlingVelocity = viewConfig.scaledMaximumFlingVelocity.toFloat()
    private val dragScroller = OverScroller(context)
    private var dragVelocityTracker: VelocityTracker? = null
    private var dragPointerId = MotionEvent.INVALID_POINTER_ID
    private var dragFlingActive = false
    private var dragDownRawX = 0f
    private var dragDownRawY = 0f
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var dragging = false
    private var pendingMoveX = 0f
    private var pendingMoveY = 0f
    private var moveFramePosted = false
    private val applyMoveRunnable = HostThreadGuard.runnable("reply_topology.drag_move") {
        moveFramePosted = false
        if (!isReleased) applyBoundedTranslation(pendingMoveX, pendingMoveY)
    }
    private val dragFlingRunnable: Runnable = HostThreadGuard.runnable("reply_topology.drag_fling") {
        if (!dragFlingActive) return@runnable
        if (isReleased || exitTouchTransparent || !isAttachedToWindow) {
            stopDragFling(commitPosition = false)
            return@runnable
        }
        val bounds = movementBounds()
        if (bounds == null || !dragScroller.computeScrollOffset()) {
            stopDragFling(commitPosition = bounds != null)
            return@runnable
        }
        translationX = dragScroller.currX.toFloat().coerceIn(bounds.minX, bounds.maxX)
        translationY = dragScroller.currY.toFloat().coerceIn(bounds.minY, bounds.maxY)
        if (dragScroller.isFinished) {
            stopDragFling(commitPosition = true)
        } else {
            postOnAnimation(dragFlingFrameRunnable())
        }
    }
    private fun dragFlingFrameRunnable(): Runnable = dragFlingRunnable
    private val applyInitialPositionRunnable = Runnable {
        val parent = boundsParentRef?.get() ?: return@Runnable
        if (!isReleased && this.parent === parent) applyInitialPosition()
    }
    private val entranceRunnable = Runnable {
        if (isReleased || !isAttachedToWindow) return@Runnable
        animate().cancel()
        animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(180L)
            .setInterpolator(LumenEasing.standardDecelerate())
            .start()
    }

    private val parentLayoutListener = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        HostThreadGuard.run("reply_topology.parent_resize") {
            if (!isReleased) {
                updateDimensionsToParent()
                updateExplorationAvailability()
                if (!positionInitialized) applyInitialPosition()
                else applyBoundedTranslation(translationX, translationY)
            }
        }
    }

    init {
        orientation = VERTICAL
        isClickable = true
        isFocusable = true
        elevation = dp(12).toFloat()
        setBackgroundOpacity(currentOpacity, notify = false)
        contentDescription = strings.panelDescription
        defaultFocusHighlightEnabled = false

        addView(createHeader(), LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        addView(opacityRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(34)))
        addView(createStatusRow(), LayoutParams(LayoutParams.MATCH_PARENT, dp(38)))
        addView(keywordRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(KEYWORD_ROW_HEIGHT_DP)))
        addView(explorationRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(38)))
        addView(createWorkflowList(), LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        updateState(currentState)
    }

    fun bindBoundsParent(parent: ViewGroup, position: ReplyTopologyPanelPosition) {
        if (isReleased) return
        boundsParentRef?.get()?.removeOnLayoutChangeListener(parentLayoutListener)
        boundsParentRef = WeakReference(parent)
        initialPosition = position.normalized()
        positionInitialized = false
        parent.addOnLayoutChangeListener(parentLayoutListener)
        removeCallbacks(applyInitialPositionRunnable)
        post(applyInitialPositionRunnable)
    }

    fun playEntrance() {
        if (isReleased) return
        alpha = 0f
        scaleX = 0.97f
        scaleY = 0.97f
        removeCallbacks(entranceRunnable)
        post(entranceRunnable)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (exitTouchTransparent || isReleased) return false
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        return try {
            super.dispatchTouchEvent(ev)
        } finally {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
    }

    /**
     * 退出动画：与入场镜像的缩小淡出（alpha 1→0、scale 1→0.97，150ms 加速曲线），
     * 对齐自由复制气泡的退出纪律——纯视觉过渡，启动时先摘除全部交互监听并整体
     * 对触摸透明（关闭即穿透，用户可立刻操作宿主页面），动画结束或被取消都恰好
     * 回调一次 [onFinished]，由调用方统一移除并收尾（幂等兜底在调用方）。
     */
    fun playExit(onFinished: () -> Unit) {
        if (isReleased) {
            onFinished()
            return
        }
        exitTouchTransparent = true
        stopDragFling(commitPosition = false)
        recycleDragVelocityTracker()
        removeCallbacks(applyMoveRunnable)
        moveFramePosted = false
        closeTreeExplorer()
        titleView.setOnTouchListener(null)
        collapseView.setOnClickListener(null)
        closeView.setOnClickListener(null)
        retryView.setOnClickListener(null)
        continueView.setOnClickListener(null)
        releaseKeywordControls()
        opacitySeek.setOnValueChangeListener(null)
        opacitySeek.setOnSlideListener(null)
        isClickable = false
        isFocusable = false
        // 折叠/展开动画与尚未执行的入场任务让位于退出（快速呼出后立即关闭的场景）
        compactAnimator?.let { animator ->
            animator.removeAllUpdateListeners()
            animator.removeAllListeners()
            animator.cancel()
        }
        compactAnimator = null
        compactAnimating = false
        removeCallbacks(entranceRunnable)
        animate().setListener(null)
        animate()
            .alpha(0f)
            .scaleX(0.97f)
            .scaleY(0.97f)
            .setDuration(150L) // 与自由复制气泡退出同长；入场为 180L，收起略短让出视野更快
            .setInterpolator(LumenEasing.standardAccelerate())
            .setListener(object : android.animation.Animator.AnimatorListener {
                val delivered = java.util.concurrent.atomic.AtomicBoolean(false)

                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (delivered.compareAndSet(false, true)) onFinished()
                }

                override fun onAnimationCancel(animation: android.animation.Animator) {
                    if (delivered.compareAndSet(false, true)) onFinished()
                }

                override fun onAnimationStart(animation: android.animation.Animator) = Unit
                override fun onAnimationRepeat(animation: android.animation.Animator) = Unit
            })
            .start()
    }

    fun submit(snapshot: ReplyTopologyRenderSnapshot) {
        if (isReleased) return
        workflowAdapter.submit(snapshot)
        recyclerView.invalidateItemDecorations()
        updateExportAvailability()
        updateExplorationAvailability()
        treeExplorer?.submit(snapshot.graph, treeExplorer?.selection())
    }

    fun updateState(state: ReplyTopologyPanelState) {
        if (isReleased) return
        currentState = state
        titleView.text = titleText(state)
        statusView.text = statusText(state)
        statusView.setTextColor(
            if (state.phase == ReplyTopologyPanelPhase.ERROR) theme.errorColor
            else theme.secondaryTextColor
        )
        retryView.visibility = if (state.canRetry) View.VISIBLE else View.GONE
        continueView.visibility = if (state.canContinue) View.VISIBLE else View.GONE
        treeExplorer?.updateState(state)
        updateExportAvailability()
    }

    fun setBackgroundOpacity(opacity: Float, notify: Boolean) {
        if (isReleased) return
        val normalized = opacity.coerceIn(config.minBackgroundOpacity, 1f)
        currentOpacity = normalized
        surfaces.opacity(normalized)
        if (!opacitySeek.isDragging && abs(opacitySeek.value - normalized) > 0.0005f) {
            opacitySeek.setValue(normalized, animate = false)
        }
        opacityLabel.text = "${(normalized * 100f).roundToInt()}%"
        if (notify) panelListener?.onOpacityCommitted(normalized)
    }

    /**
     * 选中节点并平滑滚动至列表垂直居中。自定义 LinearSmoothScroller 的对齐计算
     * （目标行中心对齐列表中心，默认是贴顶/贴底），速度按密度调慢使短距离位移
     * 也有可感的平滑动画。目标行已可见时位移为半屏内的微滚动；不可见时由
     * LinearSmoothScroller 自行寻址后同样居中落位。
     */
    fun selectAndCenter(rpid: Long): Boolean {
        if (isReleased) return false
        val position = workflowAdapter.selectRpid(rpid)
        if (position < 0) return false
        val layoutManager = recyclerView.layoutManager as? LinearLayoutManager ?: return false
        val scroller = object : androidx.recyclerview.widget.LinearSmoothScroller(recyclerView.context) {
            override fun calculateDtToFit(
                viewStart: Int,
                viewEnd: Int,
                snapshotStart: Int,
                snapshotEnd: Int,
                snapPreference: Int
            ): Int = ((snapshotStart + snapshotEnd) / 2f).roundToInt() -
                ((viewStart + viewEnd) / 2f).roundToInt()

            override fun calculateSpeedPerPixel(displayMetrics: android.util.DisplayMetrics): Float =
                CENTER_SCROLL_MS_PER_INCH / displayMetrics.densityDpi
        }
        scroller.targetPosition = position
        layoutManager.startSmoothScroll(scroller)
        return true
    }

    /**
     * 切换用户折叠态。动画进行中的重复触发被消费（与备份页动效的稳态纪律一致），
     * 避免两次高度动画交错产生跳帧。折叠状态是用户意图，独立于任何流程状态；
     * 数据提交与状态更新在折叠态照常进行，仅列表不参与布局。
     */
    fun setUserCollapsed(collapsed: Boolean, animated: Boolean) {
        if (isReleased || compactAnimating || userCollapsed == collapsed) return
        val params = layoutParams ?: return
        val compactPx = dp(ReplyTopologyCompactMotionSpec.COMPACT_HEIGHT_DP)
        if (collapsed) {
            val currentPx = params.height.takeIf { it > 0 }
                ?: height.takeIf { it > 0 }
                ?: return
            // 面板当前高度不足以折叠（异常小或已折叠）时静默拒绝，不进入未定义中间态。
            if (currentPx <= compactPx) return
            expandedHeightPx = ReplyTopologyCompactMotionSpec.requireExpandedHeight(
                currentPx,
                compactPx
            )
        }
        val expandedPx = if (collapsed) {
            expandedHeightPx
        } else {
            val restored = expandedHeightPx.takeIf { it > compactPx } ?: return
            ReplyTopologyCompactMotionSpec.requireExpandedHeight(restored, compactPx)
        }
        userCollapsed = collapsed
        stopDragFling(commitPosition = true)
        if (collapsed) closeTreeExplorer()
        if (collapsed) clearKeywordFocus()
        updateCollapseButton()
        if (!animated) {
            compactAnimator?.let { it.removeAllUpdateListeners(); it.removeAllListeners() }
            compactAnimator?.cancel()
            compactAnimator = null
            applyCompactInstant(params, collapsed, compactPx, expandedPx)
            return
        }
        val fromPx = params.height.takeIf { it > 0 } ?: height
        val toPx = if (collapsed) compactPx else expandedPx
        val opacityFullPx = dp(ReplyTopologyCompactMotionSpec.OPACITY_ROW_HEIGHT_DP)
        val keywordFullPx = dp(KEYWORD_ROW_HEIGHT_DP)
        val explorationFullPx = dp(38)
        // 透明度行与面板总高按同一进度同步收缩/生长：它的占位连续变化使状态行文字
        // 全程保持位置连续（连贯位移）。列表为权重行，随剩余空间连续压缩/展开。
        opacityRow.visibility = View.VISIBLE
        keywordRow.visibility = View.VISIBLE
        if (fullTreeAvailable) explorationRow.visibility = View.VISIBLE
        recyclerView.visibility = View.VISIBLE
        if (collapsed) {
            setOpacityRowHeight(opacityFullPx)
            opacityRow.alpha = 1f
            setKeywordRowHeight(keywordFullPx)
            keywordRow.alpha = 1f
        } else {
            setOpacityRowHeight(1)
            opacityRow.alpha = 0f
            setKeywordRowHeight(1)
            keywordRow.alpha = 0f
        }
        recyclerView.alpha = 1f
        val opacityFromPx = if (collapsed) opacityFullPx else 1
        val opacityToPx = if (collapsed) 1 else opacityFullPx
        val keywordFromPx = if (collapsed) keywordFullPx else 1
        val keywordToPx = if (collapsed) 1 else keywordFullPx
        val explorationFromPx = if (collapsed) explorationFullPx else 1
        val explorationToPx = if (collapsed) 1 else explorationFullPx
        val animator = LumenAnimator.ofFloat(0f, 1f).apply {
            duration = if (collapsed) {
                ReplyTopologyCompactMotionSpec.COLLAPSE_DURATION_MS
            } else {
                ReplyTopologyCompactMotionSpec.EXPAND_DURATION_MS
            }
            interpolator = compactInterpolator
            addUpdateListener { animation ->
                if (isReleased) {
                    animation.cancel()
                    return@addUpdateListener
                }
                val progress = animation.animatedFraction
                params.height = ReplyTopologyCompactMotionSpec.heightAt(progress, fromPx, toPx)
                layoutParams = params
                setOpacityRowHeight(
                    ReplyTopologyCompactMotionSpec.heightAt(progress, opacityFromPx, opacityToPx)
                )
                opacityRow.alpha =
                    ReplyTopologyCompactMotionSpec.opacityRowAlphaAt(progress, collapsed)
                setKeywordRowHeight(
                    ReplyTopologyCompactMotionSpec.heightAt(progress, keywordFromPx, keywordToPx)
                )
                keywordRow.alpha = ReplyTopologyCompactMotionSpec.opacityRowAlphaAt(progress, collapsed)
                if (fullTreeAvailable) {
                    explorationRow.layoutParams = explorationRow.layoutParams.apply {
                        height = ReplyTopologyCompactMotionSpec.heightAt(progress, explorationFromPx, explorationToPx)
                    }
                    explorationRow.alpha = keywordRow.alpha
                }
                // 展开时高度增长会压缩 movementBounds 上限，逐帧钳制保证面板始终完整在屏内。
                applyBoundedTranslation(translationX, translationY)
            }
            addListener(object : android.animation.Animator.AnimatorListener {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    compactAnimating = false
                    if (isReleased) return
                    finalizeCompactState(collapsed)
                }

                override fun onAnimationStart(animation: android.animation.Animator) = Unit
                override fun onAnimationCancel(animation: android.animation.Animator) = Unit
                override fun onAnimationRepeat(animation: android.animation.Animator) = Unit
            })
        }
        compactAnimator = animator
        compactAnimating = true
        animator.start()
    }

    private fun toggleCollapsed() {
        setUserCollapsed(!userCollapsed, animated = true)
    }

    /** 立即（无动画）落到目标折叠态；用于测试钩子与未来的流程化调用。 */
    private fun applyCompactInstant(params: ViewGroup.LayoutParams, collapsed: Boolean, compactPx: Int, expandedPx: Int) {
        params.height = if (collapsed) compactPx else expandedPx
        layoutParams = params
        finalizeCompactState(collapsed)
    }

    /** 折叠/展开的终态复位：透明度行归位满高、可见性与 alpha 复位，并按最终高度重新钳制位置。 */
    private fun finalizeCompactState(collapsed: Boolean) {
        if (collapsed) {
            opacityRow.visibility = View.GONE
            keywordRow.visibility = View.GONE
            explorationRow.visibility = View.GONE
            recyclerView.visibility = View.GONE
        } else {
            opacityRow.visibility = View.VISIBLE
            keywordRow.visibility = View.VISIBLE
            setKeywordRowHeight(dp(KEYWORD_ROW_HEIGHT_DP))
            explorationRow.layoutParams = explorationRow.layoutParams.apply { height = dp(38) }
            explorationRow.visibility = if (fullTreeAvailable) View.VISIBLE else View.GONE
            setOpacityRowHeight(dp(ReplyTopologyCompactMotionSpec.OPACITY_ROW_HEIGHT_DP))
            recyclerView.visibility = View.VISIBLE
        }
        opacityRow.alpha = 1f
        keywordRow.alpha = 1f
        explorationRow.alpha = 1f
        recyclerView.alpha = 1f
        applyBoundedTranslation(translationX, translationY)
    }

    private fun setOpacityRowHeight(px: Int) {
        (opacityRow as? ViewGroup)?.clipChildren = px < dp(ReplyTopologyCompactMotionSpec.OPACITY_ROW_HEIGHT_DP)
        opacityRow.layoutParams?.let { layoutParams ->
            layoutParams.height = px
            opacityRow.layoutParams = layoutParams
        }
    }

    private fun setKeywordRowHeight(px: Int) {
        keywordRow.layoutParams?.let { params ->
            params.height = px
            keywordRow.layoutParams = params
        }
    }

    private fun updateCollapseButton() {
        collapseView.text = if (userCollapsed) strings.expandPanel else strings.collapsePanel
        collapseView.contentDescription = if (userCollapsed) {
            strings.expandDescription
        } else {
            strings.collapseDescription
        }
        if (userCollapsed) {
            announceForAccessibility(strings.expandDescription)
        } else {
            announceForAccessibility(strings.collapseDescription)
        }
    }

    /**
     * 先清除所有强引用和帧回调再从 parent 移除。返回的 Listener 仅供 Controller 在清理
     * 完成后通知一次关闭原因；重复调用返回 null。
     */
    fun releaseResources(): ReplyTopologyPanelListener? {
        if (isReleased) return null
        isReleased = true
        surfaces.close()
        closeTreeExplorer()
        animate().setListener(null)
        animate().cancel()
        compactAnimator?.let { animator ->
            animator.removeAllUpdateListeners()
            animator.removeAllListeners()
            animator.cancel()
        }
        compactAnimator = null
        stopDragFling(commitPosition = false)
        recycleDragVelocityTracker()
        removeCallbacks(applyMoveRunnable)
        removeCallbacks(applyInitialPositionRunnable)
        removeCallbacks(entranceRunnable)
        moveFramePosted = false
        boundsParentRef?.get()?.removeOnLayoutChangeListener(parentLayoutListener)
        boundsParentRef = null
        titleView.setOnTouchListener(null)
        collapseView.setOnClickListener(null)
        closeView.setOnClickListener(null)
        retryView.setOnClickListener(null)
        continueView.setOnClickListener(null)
        releaseKeywordControls()
        opacitySeek.dispose()
        workflowAdapter.release()
        recyclerView.adapter = null
        recyclerView.recycledViewPool.clear()
        runCatching { recyclerView.removeItemDecoration(trackDecoration) }
        val listener = panelListener
        panelListener = null
        hostRef.clear()
        return listener
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (isReleased) return
        val host = hostRef.get()
        if (host != null) {
            host.onUnexpectedDetach(session, this)
        } else {
            releaseResources()?.onClosed(ReplyTopologyPanelCloseReason.HOST_DETACHED)
        }
    }

    private fun createHeader(): View {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(6), 0)
        }
        titleView.apply {
            text = config.title
            textSize = 16f
            setTextColor(theme.primaryTextColor)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = android.view.Gravity.CENTER_VERTICAL
            contentDescription = strings.dragDescription
            setOnTouchListener(::onHeaderTouch)
        }
        closeView.apply {
            text = "×"
            textSize = 25f
            gravity = android.view.Gravity.CENTER
            setTextColor(theme.primaryTextColor)
            background = circleRipple()
            contentDescription = strings.closeDescription
            isClickable = true
            isFocusable = true
            setOnClickListener { hostRef.get()?.onCloseRequested(session) }
        }
        collapseView.apply {
            text = strings.collapsePanel
            textSize = 12f
            gravity = android.view.Gravity.CENTER
            setTextColor(theme.accentColor)
            setPadding(dp(10), 0, dp(10), 0)
            styleChip(this)
            contentDescription = strings.collapseDescription
            isClickable = true
            isFocusable = true
            setOnClickListener { toggleCollapsed() }
        }
        row.addView(titleView, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        row.addView(collapseView, LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)))
        row.addView(closeView, LayoutParams(dp(40), dp(40)))
        return row
    }

    private fun opacitySliderPalette(): LumenPalette = LumenPalette(
        primary = theme.accentColor,
        onPrimary = Color.WHITE,
        secondary = theme.accentColor,
        tertiary = theme.accentColor,
        surface = theme.backgroundColor,
        background = theme.backgroundColor,
        surfaceVariant = theme.trackColor,
        textPrimary = theme.primaryTextColor,
        textSecondary = theme.secondaryTextColor
    )

    private fun createOpacityRow(): View {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(14), 0, dp(10), 0)
        }
        val hint = TextView(context).apply {
            text = strings.opacityLabel
            textSize = 12f
            setTextColor(theme.secondaryTextColor)
            maxLines = 1
        }
        opacitySeek.apply {
            val minOpacity = config.minBackgroundOpacity.coerceAtMost(0.99f)
            contentDescription = strings.opacityDescription
            valueFormatter = LumenSliderValueFormatter { "${(it * 100f).roundToInt()}%" }
            configure(
                range = LumenSliderRange(from = minOpacity, to = 1f, step = 0f),
                palette = opacitySliderPalette(),
                appearance = LumenSliderAppearance.Skin(null),
                options = LumenSliderOptions(
                    shape = LumenSliderShape.CAPSULE,
                    capsuleHeightDp = 28f,
                    showTicks = false
                ),
                value = currentOpacity.coerceIn(minOpacity, 1f)
            )
            isEnabled = config.minBackgroundOpacity < 1f
            setOnValueChangeListener { slider, value, fromUser ->
                HostThreadGuard.run("reply_topology.opacity_change") {
                    if (!fromUser || isReleased || exitTouchTransparent) return@run
                    setBackgroundOpacity(value, notify = !slider.isDragging)
                }
            }
            setOnSlideListener(object : LumenSliderSlideListener {
                override fun onSlideFinished(slider: LumenSlider, value: Float) {
                    HostThreadGuard.run("reply_topology.opacity_commit") {
                        if (isReleased || exitTouchTransparent) return@run
                        setBackgroundOpacity(value, notify = true)
                    }
                }
            })
        }
        opacityLabel.apply {
            textSize = 12f
            gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
            setTextColor(theme.secondaryTextColor)
            text = "${(currentOpacity * 100f).roundToInt()}%"
        }
        row.addView(hint, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        row.addView(opacitySeek, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = dp(8)
            marginEnd = dp(8)
        })
        row.addView(opacityLabel, LayoutParams(dp(42), LayoutParams.MATCH_PARENT))
        return row
    }

    private fun createStatusRow(): View {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(10), 0)
        }
        statusView.apply {
            textSize = 12f
            setTextColor(theme.secondaryTextColor)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        retryView.setOnClickListener { panelListener?.onRetryRequested() }
        continueView.setOnClickListener { panelListener?.onContinueRequested() }
        row.addView(statusView, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        row.addView(retryView, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)))
        row.addView(continueView, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)))
        return row
    }

    private fun createExplorationRow(): View {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(10), 0)
            visibility = View.GONE
        }
        explorationHint.apply {
            text = strings.compressedHint
            textSize = 11f
            setTextColor(theme.secondaryTextColor)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        fullTreeView.visibility = View.VISIBLE
        fullTreeView.setOnClickListener {
            HostThreadGuard.run("reply_topology.full_tree") { showTreeExplorer(workflowAdapter.selectedNode(), path = false) }
        }
        row.addView(explorationHint, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        row.addView(fullTreeView, LayoutParams(LayoutParams.WRAP_CONTENT, dp(32)))
        return row
    }

    private fun updateExplorationAvailability() {
        val areaWidth = recyclerView.width.takeIf { it > 0 } ?: width
        val layout = ReplyTopologyTrackLayout.resolve(areaWidth.toFloat(), density, resources.configuration.fontScale)
        fullTreeAvailable = (workflowAdapter.currentGraph()?.size ?: 0) > 0
        explorationHint.visibility = if (workflowAdapter.hasCompressedDepth(layout.maxLane)) View.VISIBLE else View.INVISIBLE
        fullTreeView.isEnabled = fullTreeAvailable && !isReleased && !exitTouchTransparent
        if (!compactAnimating) explorationRow.visibility = if (fullTreeAvailable && !userCollapsed) View.VISIBLE else View.GONE
    }

    private fun showTreeExplorer(rpid: Long?, path: Boolean) {
        if (isReleased || exitTouchTransparent || !isAttachedToWindow || windowToken == null) return
        val graph = workflowAdapter.currentGraph() ?: return
        val parent = boundsParentRef?.get()?.takeIf { it === this.parent && it.windowToken == windowToken } ?: return
        clearKeywordFocus()
        closeTreeExplorer()
        val viewer = ReplyTopologyTreeExplorer(context, theme, strings,
            onLocate = { selected ->
                if (selectAndCenter(selected)) { panelListener?.onNodeSelected(selected); true } else false
            },
            onText = { anchor, message -> panelListener?.onNodeFullTextRequested(anchor, message) },
            onRetry = { panelListener?.onRetryRequested() },
            onContinue = { panelListener?.onContinueRequested() },
            onClose = { closeTreeExplorer(it) }
        )
        treeExplorer = viewer
        runCatching {
            viewer.updateState(currentState)
            var z = this.z
            for (index in 0 until parent.childCount) parent.getChildAt(index).z.takeIf { it.isFinite() }?.let { z = maxOf(z, it) }
            viewer.z = z + density
            val params = if (parent is android.widget.FrameLayout) android.widget.FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, android.view.Gravity.TOP or android.view.Gravity.START
            ) else ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            parent.addView(viewer, params)
            viewer.submit(graph, rpid, initialPath = rpid.takeIf { path })
            viewer.alpha = 0f
            LumenAnimator.property(viewer).alpha(1f).setDuration(160L).setInterpolator(LumenEasing.standardDecelerate()).start()
        }.onFailure { closeTreeExplorer(viewer) }.onSuccess {
            HostThreadGuard.run("reply_topology.tree_load_all") { panelListener?.onFullTreeRequested() }
        }
    }

    private fun closeTreeExplorer(expected: ReplyTopologyTreeExplorer? = treeExplorer) {
        val current = expected ?: return
        if (treeExplorer === current) treeExplorer = null
        current.release()
        runCatching { (current.parent as? ViewGroup)?.removeView(current) }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!isReleased) {
            updateExplorationAvailability()
            if (positionInitialized) applyBoundedTranslation(translationX, translationY)
        }
    }

    private fun updateDimensionsToParent() {
        val parent = boundsParentRef?.get() ?: return
        if (parent.width <= 0 || parent.height <= 0) return
        readInsets(parent, systemBarInsets)
        if (parentViewportWidth == parent.width && parentViewportHeight == parent.height && lastParentInsets == systemBarInsets) return
        parentViewportWidth = parent.width
        parentViewportHeight = parent.height
        lastParentInsets.set(systemBarInsets)
        val availableWidth = (parent.width - systemBarInsets.left - systemBarInsets.right - dp(16)).coerceAtLeast(1)
        val availableHeight = (parent.height - systemBarInsets.top - systemBarInsets.bottom - dp(16)).coerceAtLeast(1)
        val newWidth = ReplyTopologyPanelSizing.dimension(availableWidth, density, config.widthFraction, config.minWidthDp, config.maxWidthDp)
        val newHeight = ReplyTopologyPanelSizing.dimension(availableHeight, density, config.heightFraction, config.minHeightDp, config.maxHeightDp)
        val params = layoutParams ?: return
        compactAnimator?.let { it.removeAllUpdateListeners(); it.removeAllListeners(); it.cancel() }
        compactAnimator = null
        compactAnimating = false
        stopDragFling(commitPosition = false)
        expandedHeightPx = newHeight
        params.width = newWidth
        params.height = if (userCollapsed) minOf(dp(ReplyTopologyCompactMotionSpec.COMPACT_HEIGHT_DP), availableHeight) else newHeight
        layoutParams = params
        finalizeCompactState(userCollapsed)
    }

    private fun createKeywordRow(): View {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(10), 0)
        }
        filterInput.apply {
            textSize = 12f
            setSingleLine(true)
            hint = strings.filterHint
            contentDescription = strings.filterHint
            setTextColor(theme.primaryTextColor)
            setHintTextColor(theme.secondaryTextColor)
            setPadding(dp(7), 0, dp(7), 0)
            styleChip(this)
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            addTextChangedListener(keywordWatcher)
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_DONE) false else {
                    HostThreadGuard.run("reply_topology.keyword_done") { clearKeywordFocus() }
                    true
                }
            }
        }
        exportView.visibility = View.VISIBLE
        exportView.contentDescription = strings.export
        exportView.setOnClickListener {
            HostThreadGuard.run("reply_topology.export") { exportCurrentTopology() }
        }
        row.addView(filterInput, LayoutParams(0, dp(30), 1f).apply { marginEnd = dp(6) })
        row.addView(exportView, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)))
        updateExportAvailability()
        return row
    }

    private fun updateExportAvailability() {
        exportView.isEnabled = !isReleased && !exitTouchTransparent && workflowAdapter.visibleCount() > 0
        exportView.alpha = if (exportView.isEnabled) 1f else 0.45f
    }

    private fun exportCurrentTopology() {
        if (isReleased || exitTouchTransparent) return
        when (val exported = workflowAdapter.exportText()) {
            ReplyTopologyExportText.Result.Empty ->
                Toast.makeText(context, strings.exportEmpty, Toast.LENGTH_SHORT).show()
            ReplyTopologyExportText.Result.TooLarge ->
                Toast.makeText(context, strings.exportTooLarge, Toast.LENGTH_SHORT).show()
            is ReplyTopologyExportText.Result.Ready -> {
                val copied = runCatching {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        ?: error("clipboard-unavailable")
                    val clip = ClipData.newPlainText(strings.title, exported.text)
                    ReplyTopologyClipboardWrite.write(clip) { clipboard.setPrimaryClip(clip) }
                }.isSuccess
                val message = if (copied) strings.exportSuccess.format(exported.count) else strings.exportFailed
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun clearKeywordFocus() {
        if (!filterInput.hasFocus()) return
        val token = filterInput.windowToken
        filterInput.clearFocus()
        if (token != null) runCatching {
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                ?.hideSoftInputFromWindow(token, 0)
        }
    }

    private fun releaseKeywordControls() {
        fullTreeView.setOnClickListener(null)
        filterInput.removeTextChangedListener(keywordWatcher)
        filterInput.setOnEditorActionListener(null)
        clearKeywordFocus()
        filterInput.isEnabled = false
        exportView.setOnClickListener(null)
        exportView.isEnabled = false
    }

    private fun createWorkflowList(): View {
        recyclerView.apply {
            layoutManager = object : LinearLayoutManager(context) {
                init { initialPrefetchItemCount = 8 }
                override fun collectAdjacentPrefetchPositions(dx: Int, dy: Int, state: RecyclerView.State, registry: RecyclerView.LayoutManager.LayoutPrefetchRegistry) {
                    HostThreadGuard.run("reply_topology.row_prefetch") {
                        if (isReleased || dy == 0 || state.itemCount == 0) return@run
                        val forward = dy > 0
                        val edge = if (forward) findLastVisibleItemPosition() else findFirstVisibleItemPosition()
                        if (edge == RecyclerView.NO_POSITION) return@run
                        val distance = kotlin.math.abs(dy.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        for (step in 1..4) {
                            val position = edge + if (forward) step else -step
                            val priorityDistance = (distance.toLong() + (step - 1) * dp(66).toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                            if (position in 0 until state.itemCount) registry.addPosition(position, priorityDistance)
                        }
                    }
                }
            }
            setItemViewCacheSize(8)
            adapter = workflowAdapter
            setHasFixedSize(true)
            itemAnimator = null
            isNestedScrollingEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            clipToPadding = false
            setPadding(0, dp(2), 0, dp(8))
            addItemDecoration(trackDecoration)
            contentDescription = strings.listDescription
        }
        return recyclerView
    }

    private fun actionChip(label: String) = TextView(context).apply {
        text = label
        textSize = 12f
        setTextColor(theme.accentColor)
        gravity = android.view.Gravity.CENTER
        setPadding(dp(10), 0, dp(10), 0)
        styleChip(this)
        isClickable = true
        isFocusable = true
        visibility = View.GONE
    }

    private fun onHeaderTouch(view: View, event: MotionEvent): Boolean =
        HostThreadGuard.call("reply_topology.header_touch", false) {
            if (isReleased || exitTouchTransparent) return@call false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    stopDragFling(commitPosition = false)
                    resetDragVelocityTracker()
                    dragPointerId = event.getPointerId(0)
                    addDragRawMovement(event)
                    dragDownRawX = event.rawX
                    dragDownRawY = event.rawY
                    dragStartX = translationX
                    dragStartY = translationY
                    pendingMoveX = dragStartX
                    pendingMoveY = dragStartY
                    dragging = false
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }

                MotionEvent.ACTION_POINTER_DOWN -> {
                    recycleDragVelocityTracker()
                    dragPointerId = MotionEvent.INVALID_POINTER_ID
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount == 1) addDragRawMovement(event)
                    val dx = event.rawX - dragDownRawX
                    val dy = event.rawY - dragDownRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) dragging = true
                    if (dragging) scheduleMove(dragStartX + dx, dragStartY + dy)
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (moveFramePosted) {
                        removeCallbacks(applyMoveRunnable)
                        moveFramePosted = false
                        applyBoundedTranslation(pendingMoveX, pendingMoveY)
                    }
                    val isUp = event.actionMasked == MotionEvent.ACTION_UP
                    var vx = 0f
                    var vy = 0f
                    if (isUp && dragging) {
                        addDragRawMovement(event)
                        val tracker = dragVelocityTracker
                        val pointerIndex = event.findPointerIndex(dragPointerId)
                        if (tracker != null && pointerIndex >= 0) {
                            tracker.computeCurrentVelocity(1000, maxFlingVelocity)
                            vx = tracker.getXVelocity(dragPointerId)
                            vy = tracker.getYVelocity(dragPointerId)
                        }
                    }
                    recycleDragVelocityTracker()
                    dragPointerId = MotionEvent.INVALID_POINTER_ID
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    if (dragging && isUp) {
                        if (!startDragFling(vx, vy)) {
                            panelListener?.onPositionCommitted(currentNormalizedPosition())
                        }
                    }
                    dragging = false
                    true
                }

                else -> false
            }
        }

    private fun startDragFling(rawVx: Float, rawVy: Float): Boolean {
        val bounds = movementBounds() ?: return false
        val velocity = ReplyTopologyDragFlingPolicy.resolveVelocity(
            rawVx = rawVx,
            rawVy = rawVy,
            currentX = translationX,
            currentY = translationY,
            minX = bounds.minX,
            maxX = bounds.maxX,
            minY = bounds.minY,
            maxY = bounds.maxY,
            minFlingVelocity = minFlingVelocity,
            maxFlingVelocity = maxFlingVelocity
        )
        if (!velocity.isActive) return false
        stopDragFling(commitPosition = false)
        dragScroller.fling(
            translationX.roundToInt(),
            translationY.roundToInt(),
            velocity.vx,
            velocity.vy,
            bounds.minX.roundToInt(),
            bounds.maxX.roundToInt(),
            bounds.minY.roundToInt(),
            bounds.maxY.roundToInt()
        )
        if (dragScroller.isFinished) return false
        dragFlingActive = true
        postOnAnimation(dragFlingRunnable)
        return true
    }

    private fun stopDragFling(commitPosition: Boolean) {
        val wasActive = dragFlingActive
        if (wasActive) {
            dragFlingActive = false
            removeCallbacks(dragFlingRunnable)
        }
        if (!dragScroller.isFinished) dragScroller.abortAnimation()
        if (wasActive && commitPosition && !isReleased && !exitTouchTransparent) {
            panelListener?.onPositionCommitted(currentNormalizedPosition())
        }
    }

    private fun resetDragVelocityTracker() {
        dragVelocityTracker?.clear() ?: run { dragVelocityTracker = VelocityTracker.obtain() }
    }

    private fun addDragRawMovement(event: MotionEvent) {
        val tracker = dragVelocityTracker ?: return
        val copy = MotionEvent.obtain(event)
        try {
            copy.setLocation(event.rawX, event.rawY)
            tracker.addMovement(copy)
        } finally {
            copy.recycle()
        }
    }

    private fun recycleDragVelocityTracker() {
        dragVelocityTracker?.recycle()
        dragVelocityTracker = null
    }

    private fun scheduleMove(x: Float, y: Float) {
        pendingMoveX = x
        pendingMoveY = y
        if (moveFramePosted) return
        moveFramePosted = true
        postOnAnimation(applyMoveRunnable)
    }

    private fun applyInitialPosition() {
        val bounds = movementBounds() ?: return
        val x = bounds.minX + (bounds.maxX - bounds.minX) * initialPosition.horizontalFraction
        val y = bounds.minY + (bounds.maxY - bounds.minY) * initialPosition.verticalFraction
        applyBoundedTranslation(x, y)
        positionInitialized = true
    }

    private fun applyBoundedTranslation(x: Float, y: Float) {
        val bounds = movementBounds() ?: return
        translationX = x.coerceIn(bounds.minX, bounds.maxX)
        translationY = y.coerceIn(bounds.minY, bounds.maxY)
    }

    private fun currentNormalizedPosition(): ReplyTopologyPanelPosition {
        val bounds = movementBounds() ?: return initialPosition
        val xRange = (bounds.maxX - bounds.minX).coerceAtLeast(1f)
        val yRange = (bounds.maxY - bounds.minY).coerceAtLeast(1f)
        return ReplyTopologyPanelPosition(
            ((translationX - bounds.minX) / xRange).coerceIn(0f, 1f),
            ((translationY - bounds.minY) / yRange).coerceIn(0f, 1f)
        )
    }

    private fun movementBounds(): MovementBounds? {
        val parent = boundsParentRef?.get() ?: return null
        if (parent.width <= 0 || parent.height <= 0 || width <= 0 || height <= 0) return null
        readInsets(parent, systemBarInsets)
        val edge = dp(8).toFloat()
        val minX = systemBarInsets.left + edge
        val minY = systemBarInsets.top + edge
        reusableMovementBounds.set(
            minX = minX,
            maxX = (parent.width - systemBarInsets.right - width - edge).coerceAtLeast(minX),
            minY = minY,
            maxY = (parent.height - systemBarInsets.bottom - height - edge).coerceAtLeast(minY)
        )
        return reusableMovementBounds
    }

    private fun readInsets(view: View, out: Rect) {
        replyTopologyWindowInsets(view, out)
    }

    private fun titleText(state: ReplyTopologyPanelState): String {
        val expected = state.expectedCount?.takeIf { it > 0 }
        return if (state.loadedCount > 0 || expected != null) {
            val progress = expected?.let { "${state.loadedCount}/$it" } ?: state.loadedCount.toString()
            "${config.title} · $progress"
        } else config.title
    }

    private fun statusText(state: ReplyTopologyPanelState): String {
        state.message?.takeIf { it.isNotBlank() }?.let { return it }
        return when (state.phase) {
            ReplyTopologyPanelPhase.IDLE -> strings.idleMessage
            ReplyTopologyPanelPhase.LOADING -> strings.loadingMessage
            ReplyTopologyPanelPhase.COMPLETE -> strings.completeMessage
            ReplyTopologyPanelPhase.PARTIAL -> strings.partialMessage
            ReplyTopologyPanelPhase.ERROR -> strings.errorMessage
            ReplyTopologyPanelPhase.RESOURCE_LIMIT -> strings.resourceLimitMessage
            ReplyTopologyPanelPhase.LOCATING -> strings.locatingMessage
        }
    }

    private fun circleRipple(): RippleDrawable {
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(theme.rippleColor), null, mask)
    }

    private fun styleChip(view: View) {
        surfaces.chip(view, withAlpha(theme.accentColor, 0.10f))
        val mask = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(Color.WHITE)
        }
        view.foreground = RippleDrawable(ColorStateList.valueOf(theme.rippleColor), null, mask)
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private fun withAlpha(color: Int, alpha: Float): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0f, 1f) * 255f).roundToInt() shl 24)

    private companion object {
        const val KEYWORD_ROW_HEIGHT_DP = 38
    }

    private class MovementBounds {
        var minX = 0f
            private set
        var maxX = 0f
            private set
        var minY = 0f
            private set
        var maxY = 0f
            private set

        fun set(minX: Float, maxX: Float, minY: Float, maxY: Float) {
            this.minX = minX
            this.maxX = maxX
            this.minY = minY
            this.maxY = maxY
        }
    }
}

/** 选中节点居中滚动的速度（毫秒/英寸）：短距离位移也保留可感的平滑动画。 */
private const val CENTER_SCROLL_MS_PER_INCH = 120f

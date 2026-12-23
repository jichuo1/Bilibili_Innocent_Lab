// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.os.Bundle
import android.os.Looper
import android.os.MessageQueue
import android.util.Log
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.NestedScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.ui.interaction.ElasticInteractionController
import com.Bilibili_Innocent_Lab.xposedmodule.ui.skin.runtime.ModuleMemoryPressureHub
import com.Bilibili_Innocent_Lab.xposedmodule.ui.skin.runtime.ModuleMemoryPressureListener
import com.Bilibili_Innocent_Lab.xposedmodule.ui.view.MaterialSwitch
import com.lumen.coacervation.engine.glow.GlowBackdropTarget
import com.lumen.coacervation.engine.glow.GlowFloatingChrome
import com.lumen.coacervation.engine.glow.GlowLegibilityPolicy
import com.lumen.coacervation.engine.glow.GlowScrollEdge
import com.lumen.coacervation.engine.glow.GlowScrollEdgePolicy
import com.lumen.coacervation.engine.widget.LumenNavigationBar
import com.lumen.coacervation.engine.widget.NavigationBarColors
import com.lumen.coacervation.engine.widget.NavigationBarSurface
import io.github.jichuo1.meguviz.android.extensions.child
import io.github.jichuo1.meguviz.android.extensions.firstChildOrNull
import io.github.jichuo1.meguviz.android.extensions.removeSelf
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.textToString
import io.github.jichuo1.meguviz.android.extensions.toast
import io.github.jichuo1.meguviz.android.runtime.core.Registration
import io.github.jichuo1.meguviz.ui.UiSession
import io.github.jichuo1.meguviz.ui.prewarm.PrewarmStop
import io.github.jichuo1.meguviz.ui.prewarm.PrewarmSubmission
import io.github.jichuo1.meguviz.ui.prewarm.PrewarmWork
import io.github.jichuo1.meguviz.ui.prewarm.UiPrewarmer
import kotlin.math.roundToInt

/** Owns final page construction and arrangement; setting identity and state exist before Views. */
internal class SettingsHomePresenter(
    private val activity: MainActivity,
    private val shell: LinearLayout,
    private val originalScroll: NestedScrollView,
    private val store: SettingStore,
    /** 每页的构建计划：最小工作单元是一个步骤（一张卡、一个进阶分类），而不是整页。 */
    private val planPage: (Int, LinearLayout) -> SettingsPagePlan,
    private val floatingToolbar: View?,
    private val savedState: Bundle?,
    private val installStretch: (View, () -> Boolean) -> View?,
    private val finishStretch: (View?) -> Unit,
    private val skinPositionChanged: () -> Unit,
    private val skinScrollPositionChanged: (View) -> Unit,
    private val skinContentSource: (View) -> Unit,
    private val navigationChanged: () -> Unit,
    private val navigationTouched: () -> Unit,
    private val prewarmSession: () -> UiSession? = { null },
    private val skinSurfaceTransformChanged: (View) -> Unit = { skinPositionChanged() }
) : SettingsFavoritesRepository.Observer {
    internal data class Entry(val id: String, val title: String)

    private companion object {
        const val TAG = "SettingsHomePresenter"
        /** 一帧（120Hz≈8.3ms）多一点的余量；只用于事后判断是否让出剩余页，不能抢占构造。 */
        const val PREWARM_UNIT_BUDGET_NANOS = 12_000_000L
    }

    private val density = activity.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()
    private val pager = SettingsPagePager(activity)
    // pager 的直接容器：只装会从悬浮栏下穿过的内容与滚动边缘溶解层，两栏是它的兄弟。
    private val backdropTarget = GlowBackdropTarget(activity)
    private var floatingChrome: GlowFloatingChrome? = null
    private var textChain: SettingsPageTextChain? = null
    private val pageCount = 5
    private val headings = ArrayList<View>(pageCount)
    private var navigation: LumenNavigationBar? = null
    private var navigationRail: AdaptiveNavigationRail? = null
    private var topInsetRegistration: Registration? = null
    private var chromeMode = NavigationChromeMode.BOTTOM_BAR
    private var favoriteSpanCount = 1
    private var contentStartPadPx = 0
    private var contentEndPadPx = 0
    private var favoritesStartPadPx = 0
    private var favoritesEndPadPx = 0
    private var headerHorizontalStartMarginPx = -1
    private var headerHorizontalEndMarginPx = -1
    private val contents = List(pageCount) { LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
    } }
    private val builtPages = BooleanArray(pageCount).apply { this[0] = true }
    private val buildingPages = BooleanArray(pageCount)
    private val failedPages = arrayOfNulls<String>(pageCount)
    // 已开始但未完成的页面保留各自的计划（游标），预建被打断后从原处继续；完成后释放。
    private val plans = arrayOfNulls<SettingsPagePlan>(pageCount)
    private val unitNanos = arrayOfNulls<List<Long>>(pageCount)
    private val scrollRestore = SettingsPageScrollRestore(List(pageCount) {
        savedState?.getInt("settings_home_scroll_$it", 0) ?: 0
    })
    private val restoreListeners = arrayOfNulls<View.OnLayoutChangeListener>(pageCount)
    private val scrolls = List(pageCount) { index -> SettingsHomeScrollView(activity,
        { cancelPageRestore(index); userNavigated() },
        { cancelPageRestore(index); navigationTouched() }
    ).apply {
        onScrollPositionChanged = skinScrollPositionChanged
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        // The last row must be reachable above the floating chrome, while content can pass behind it.
        setPadding(0, dp(8), 0, dp(96))
    } }
    private val stretches = mutableListOf<View?>()
    private val peerDisposers = mutableListOf<() -> Unit>()
    private var afterEdit: ((Boolean) -> Unit)? = null
    private var disposed = false
    private var prewarmer: UiPrewarmer? = null
    private var prewarmIdleQueued = false
    private var prewarmFirstFrameDrawn = false
    private var prewarmDrawObserver: ViewTreeObserver? = null
    private var prewarmDrawListener: ViewTreeObserver.OnDrawListener? = null
    private val prewarmQueuedPages = BooleanArray(pageCount)
    private var prewarmAllowed = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    private var prewarmTouchActive = false
    private val idleQueue = Looper.getMainLooper().queue
    private val onPrewarmIdle = MessageQueue.IdleHandler {
        prewarmIdleQueued = false
        if (canPrewarm()) submitPrewarm()
        false
    }
    private val armPrewarmIdle = Runnable {
        if (canPrewarm()) idleQueue.addIdleHandler(onPrewarmIdle) else prewarmIdleQueued = false
    }
    private val onPrewarmFirstDraw = ViewTreeObserver.OnDrawListener {
        prewarmFirstFrameDrawn = true
        shell.post {
            clearFirstDrawListener()
            if (canPrewarm()) armNextFramePrewarm()
        }
    }
    private val prewarmAttachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = schedulePrewarm()
        override fun onViewDetachedFromWindow(view: View) {
            cancelPrewarmAdmission()
            prewarmQueuedPages.fill(false)
            prewarmer?.onDetached()
        }
    }
    private val pressureListener = ModuleMemoryPressureListener { onLowMemory() }

    /** 弹窗队列派发前要先问：disposed 后 edit 会静默丢弃且不回调，队列会永久卡死。 */
    internal val isDisposed: Boolean get() = disposed
    private var revealingPage = false
    private var previousPage = 0
    private var manageButton: View? = null
    // 顶部悬浮栏与底部悬浮栏各自的高度（px）；滚动页用它们做内缩，
    // 静止时内容从两栏下沿开始，滚动时从栏背后穿过被盖住。
    private var headerInset = 0
    private var dockInset = dp(96)
    /**
     * 状态栏（含刘海）高度。页面层铺到窗口顶端，内容从状态栏背后滑过（2026-09-23 用户要求：
     * 状态栏任何时刻都透出内容，而不只是长按弹性临时放开祖先裁剪的那一下）；由顶部胶囊的
     * 外边距与滚动页内缩让开它，而不是让根布局整体下移。
     */
    private var systemTopInset = 0
    private var header: View? = null
    private val favoriteRows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    internal var state: SettingsFavoritesState? = null
        private set
    internal var editing = false
        private set
    internal val entries: List<Entry> = store.descriptors.filter { it.favoriteEligible }
        .map { Entry(it.id, activity.getString(it.titleRes)) }
    val searchRoots: List<ViewGroup> get() = contents.drop(1)

    fun install() {
        pager.onPositionChanged = {
            ensurePage(pager.pagePosition.toInt().coerceIn(0, pageCount - 1))
            ensurePage(kotlin.math.ceil(pager.pagePosition.toDouble()).toInt().coerceIn(0, pageCount - 1))
            navigation?.setPageProgress(pager.pagePosition, notifyPositionChanged = false)
            navigationRail?.setPageProgress(pager.pagePosition, notifyPositionChanged = false)
            skinPositionChanged()
            floatingChrome?.onContentMoved()
            textChain?.onPositionChanged()
        }
        shell.removeView(originalScroll)

        val titleIds = intArrayOf(R.string.settings_home_favorites, R.string.settings_home_purify,
            R.string.settings_home_enhance, R.string.settings_home_beautify, R.string.settings_home_module)
        val descriptionIds = intArrayOf(R.string.settings_home_favorites_hint, R.string.settings_home_purify_hint,
            R.string.settings_home_enhance_hint, R.string.settings_home_beautify_hint, R.string.settings_home_module_hint)
        val manage = TextView(activity).apply {
            text = activity.getString(R.string.settings_favorites_manage)
            textSize = 14f
            textColor = activity.getColor(R.color.colorTextDark)
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = activity.skinFloatingBackground(activity.monetColors.surface, 24f)
            foreground = activity.selfRippleBackground(24f)
            isFocusable = true
            isEnabled = false
            setOnClickListener { activity.showSettingsFavoritesDialog(anchor = it) }
        }
        manageButton = manage
        contents.forEachIndexed { index, content ->
            val heading = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(22), dp(9), dp(22), dp(18))
                val title = TextView(activity).apply {
                    text = activity.getString(titleIds[index]); textSize = 29f
                    setTypeface(typeface, Typeface.BOLD)
                    textColor = activity.getColor(R.color.colorTextDark)
                    androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
                }
                addView(LinearLayout(activity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(title, LinearLayout.LayoutParams(0, -2, 1f))
                    if (index == 0) addView(manage, LinearLayout.LayoutParams(-2, -2).apply {
                        marginStart = dp(12)
                    })
                })
                addView(TextView(activity).apply {
                    text = activity.getString(descriptionIds[index]); textSize = 13f
                    textColor = activity.getColor(R.color.colorTextGray)
                    setPadding(0, dp(6), 0, 0)
                })
            }
            content.addView(heading, 0)
            headings += heading
            scrolls[index].addView(content, ViewGroup.LayoutParams(-1, -2))
            pager.addView(scrolls[index], FrameLayout.LayoutParams(-1, -1))
            stretches += installStretch(scrolls[index]) { pager.selectedPage == index && pager.isSettled }
        }
        favoriteRows.clipChildren = false
        favoriteRows.clipToPadding = false
        contents[0].addView(favoriteRows, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(15), 0, dp(15), 0)
        })
        val pageLayer = object : FrameLayout(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val widthPx = View.MeasureSpec.getSize(widthMeasureSpec)
                val heightPx = View.MeasureSpec.getSize(heightMeasureSpec)
                updateAdaptiveLayout(widthPx, heightPx)
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            clipChildren = false
            clipToPadding = false
            backdropTarget.addView(pager, FrameLayout.LayoutParams(-1, -1))
            addView(backdropTarget, FrameLayout.LayoutParams(-1, -1))
        }
        shell.addView(pageLayer, LinearLayout.LayoutParams(-1, 0, 1f))
        // 底栏与顶部胶囊都是 pager 的兄弟，皮肤层可以安全地抓 pager 做透镜采样。
        skinContentSource(pager)
        val navIcons = intArrayOf(R.drawable.ic_favorites, R.drawable.ic_purify, R.drawable.ic_enhancement,
            R.drawable.ic_palette, R.drawable.ic_science)
        val navColors = NavigationBarColors(
            text = activity.getColor(R.color.colorTextGray),
            selectedText = activity.monetColors.primary,
            highlight = activity.monetColors.primary
        )
        val navBackgroundFactory: (NavigationBarSurface, Float) -> android.graphics.drawable.Drawable = { surface, radius ->
            when (surface) {
                NavigationBarSurface.BAR -> activity.skinFloatingBackground(activity.monetColors.surface, radius)
                NavigationBarSurface.SELECTION -> activity.skinChromeOverlayBackground(activity.monetColors.surface, radius, selected = true)
            }
        }
        lateinit var dock: LumenNavigationBar
        dock = LumenNavigationBar(
            context = activity,
            titles = titleIds.map(activity::getString),
            icons = navIcons,
            colors = navColors,
            backgroundFactory = navBackgroundFactory,
            onSelect = { pager.selectPage(it) },
            onUserInteraction = ::userNavigated,
            onVisualMovement = { skinSurfaceTransformChanged(dock) }
        )
        navigation = dock
        dock.tag = ElasticInteractionController.EXCLUDED_TAG
        pageLayer.addView(dock, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            setMargins(dp(32), 0, dp(32), dp(16))
        })
        dock.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (dock.isVisible && bottom > top && bottom - top != oldBottom - oldTop) {
                dockInset = bottom - top + dp(32)
                applyScrollInsets()
            }
        }
        // 顶部悬浮栏：长胶囊形，左右包住三枚按钮、上下收薄，与底部悬浮栏同款
        // 磨砂表面。内容上滚时从胶囊背后穿过被盖住，而不是在它下沿被截断。
        // 工具栏行保持透明，磨砂背景加在这层外壳上——弹性手势按"有表面的控件"
        // 提升形变组，背景若直接加在行上，三枚图标会被并成一个组、失去各自回弹。
        // 胶囊自身 isClickable：弹性控制器只把"能消费 DOWN 的命中控件"当作手势
        // 目标，长按拖动落在按钮以外的磨砂区域时，整条胶囊（含三枚按钮）一起
        // 形变位移；单击空白处无 listener，行为与之前透传给滚动页一致。
        // 按在某一枚按钮上时，命中在更深的子视图，该按钮仍是自己的形变组，
        // 各自的回弹不受影响。胶囊自身不参与朗读（子按钮自带描述）。
        val chrome = GlowFloatingChrome(backdropTarget, { activity.glowEngine }, ::edgeCoverage)
        floatingChrome = chrome
        chrome.attach(dock, GlowScrollEdge.BOTTOM, activity.getColor(R.color.colorTextGray)) { boost ->
            dock.setLegibility(boost, activity.monetColors.surface)
        }
        floatingToolbar?.let { toolbar ->
            toolbar.removeSelf()
            val header = FrameLayout(activity).apply {
                clipChildren = false
                clipToPadding = false
                // 58dp 高（48dp 按钮 + 上下各 5dp）配 29dp 圆角 = 正胶囊端头。
                background = activity.skinFloatingBackground(activity.monetColors.surface, 29f)
                isClickable = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                addView(toolbar, FrameLayout.LayoutParams(-1, -2))
            }
            pageLayer.addView(header, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
                setMargins(dp(10), dp(4) + systemTopInset, dp(10), 0)
            })
            this.header = header
            header.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop) {
                    headerInset = bottom - top + dp(8)
                    applyScrollInsets()
                }
            }
            val icons = ArrayList<ImageView>()
            fun collectIcons(view: View) {
                if (view is ImageView) icons += view
                if (view is ViewGroup) for (i in 0 until view.childCount) collectIcons(view.child(i))
            }
            collectIcons(toolbar)
            // 胶囊本体上没有文字，图标都在三枚圆按钮里：补偿只加在圆按钮上，本体与底栏一样保持清透。
            // 加厚本体时亮背景下补偿封顶，整条胶囊被洗成一层灰（2026-09-27 真机：顶栏 luma 0.635 → boost 1.0）。
            chrome.attach(
                header, GlowScrollEdge.TOP, activity.getColor(R.color.colorTextGray),
                companions = icons, thickenHost = false, onForeground = toolbarForeground(icons)
            )
        }
        lateinit var rail: AdaptiveNavigationRail
        rail = AdaptiveNavigationRail(
            context = activity,
            titles = titleIds.map(activity::getString),
            icons = navIcons,
            colors = navColors,
            backgroundFactory = navBackgroundFactory,
            onSelect = { pager.selectPage(it) },
            onUserInteraction = ::userNavigated,
            onVisualMovement = { skinSurfaceTransformChanged(rail) }
        ).apply {
            isVisible = false
            isEnabled = false
            tag = ElasticInteractionController.EXCLUDED_TAG
        }
        navigationRail = rail
        pageLayer.addView(
            rail,
            FrameLayout.LayoutParams(
                dp(AdaptiveWindowLayout.SIDE_RAIL_WIDTH_DP),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.CENTER_VERTICAL
            ).apply {
                marginStart = dp(AdaptiveWindowLayout.SIDE_RAIL_OUTER_MARGIN_DP)
                topMargin = dp(12) + systemTopInset
                bottomMargin = dp(12)
            }
        )
        chrome.attach(rail, null, activity.getColor(R.color.colorTextGray)) { boost ->
            rail.setLegibility(boost, activity.monetColors.surface)
        }
        pager.onPageSelected = { index ->
            ensurePage(index)
            stretches.getOrNull(previousPage)?.let(finishStretch)
            previousPage = index
            dock.setSelectedPage(index)
            rail.setSelectedPage(index)
        }
        pager.onMotionStarted = { stretches.forEach(finishStretch) }
        textChain = SettingsPageTextChain(pager, headings)
        pager.onUserInteraction = { if (!revealingPage) userNavigated() }
        val restored = savedState?.getInt("settings_home_page", 0)?.coerceIn(0, contents.lastIndex) ?: 0
        ensurePage(restored)
        revealingPage = true
        try { pager.selectPage(restored, false) } finally { revealingPage = false }
        previousPage = restored
        dock.setSelectedPage(restored)
        dock.setPageProgress(pager.pagePosition)
        rail.setSelectedPage(restored)
        rail.setPageProgress(pager.pagePosition)
        renderFavorites()
        SettingsFavoritesRepository.read(activity.applicationContext, this)
        installTopInset()
        // 让开冷启动首屏与入场动效；首帧绘制完成后的空闲窗口由 UiPrewarmer 逐页推进。
        shell.addOnAttachStateChangeListener(prewarmAttachment)
        ModuleMemoryPressureHub.addListener(pressureListener)
        schedulePrewarm()
    }

    /**
     * 首次切页不再在点击帧里现场构建整页：首帧画完、主线程空闲后，由 UiPrewarmer 每帧最多
     * 预建一个未建页面（相邻页优先）。用户一开始拖动或点选就整体取消，等下一次空闲再续。
     * 最小单元是页面计划里的一个步骤（见 [SettingsPagePlan]）：超出帧预算时让到下一帧，
     * 已建好的部分保留，其余已排队的页面继续推进，未完成页保留计划游标。
     */
    private fun schedulePrewarm() {
        if (!canPrewarm() || prewarmIdleQueued || builtPages.all { it }) return
        if (!prewarmFirstFrameDrawn) {
            if (prewarmDrawListener == null) {
                val observer = shell.viewTreeObserver
                if (observer.isAlive) {
                    prewarmDrawObserver = observer
                    prewarmDrawListener = onPrewarmFirstDraw
                    observer.addOnDrawListener(onPrewarmFirstDraw)
                } else {
                    prewarmFirstFrameDrawn = true
                    armNextFramePrewarm()
                }
            }
            return
        }
        armNextFramePrewarm()
    }

    private fun armNextFramePrewarm() {
        if (!canPrewarm() || prewarmIdleQueued || builtPages.all { it }) return
        prewarmIdleQueued = true
        shell.postOnAnimation(armPrewarmIdle)
    }

    private fun clearFirstDrawListener() {
        val listener = prewarmDrawListener ?: return
        val observer = prewarmDrawObserver
        prewarmDrawListener = null
        prewarmDrawObserver = null
        if (observer != null && observer.isAlive) {
            runCatching { observer.removeOnDrawListener(listener) }
        }
        val currentObserver = shell.viewTreeObserver
        if (currentObserver.isAlive && currentObserver !== observer) {
            runCatching { currentObserver.removeOnDrawListener(listener) }
        }
    }

    private fun canPrewarm() = !disposed && prewarmAllowed && !prewarmTouchActive &&
        shell.isAttachedToWindow && shell.hasWindowFocus()

    fun setPrewarmTouchActive(active: Boolean) {
        if (prewarmTouchActive == active) return
        prewarmTouchActive = active
        if (active) pausePrewarm() else schedulePrewarm()
    }

    fun onPrewarmWindowFocusChanged(focused: Boolean) {
        prewarmTouchActive = false
        if (focused) schedulePrewarm() else pausePrewarm()
    }

    private fun cancelPrewarmAdmission() {
        clearFirstDrawListener()
        shell.removeCallbacks(armPrewarmIdle)
        idleQueue.removeIdleHandler(onPrewarmIdle)
        prewarmIdleQueued = false
    }

    fun setPrewarmStarted(started: Boolean) {
        prewarmAllowed = started
        if (started) schedulePrewarm() else {
            cancelPrewarmAdmission()
            prewarmQueuedPages.fill(false)
            prewarmer?.cancel()
        }
    }

    fun onLowMemory() {
        prewarmAllowed = false
        cancelPrewarmAdmission()
        prewarmQueuedPages.fill(false)
        prewarmer?.onLowMemory()
    }

    private fun submitPrewarm() {
        if (disposed) return
        val session = prewarmSession() ?: return
        // 分页动画/回弹期间主线程在帧间也会空闲；只在静止时预建，否则让到下一帧。
        if (!pager.isSettled) { schedulePrewarm(); return }
        // maxUnitsPerWork 是一个 work 的累计单元上限：页面计划最多 MAX_STEPS 个步骤加一个收尾单元，
        // 取这个有界规模；放成 1 会在第一个单元未完成时就按 UNIT_LIMIT 误丢弃。
        val queue = prewarmer ?: UiPrewarmer.attach(session, capacity = pageCount, maxUnitsPerWork = SettingsPagePlan.MAX_UNITS,
            maxUnitNanos = PREWARM_UNIT_BUDGET_NANOS).also { prewarmer = it }
        val current = pager.selectedPage
        val order = (0 until pageCount).filter { !builtPages[it] && !prewarmQueuedPages[it] }
            .sortedBy { kotlin.math.abs(it - current) }
        for (index in order) {
            // 本单元刚推进过的页面仍是“当前”结果：否则调度器会把刚完成的单元当作过期丢弃，预算判断失效。
            var ran = false
            val submission = queue.submit(PrewarmWork(
                isCurrent = { !disposed && failedPages[index] == null && (ran || !builtPages[index]) },
                step = {
                    ran = true
                    try {
                        // 每次只推进一个单元；false 表示这一页还有后续步骤，调度器下一帧再来。
                        builtPages[index] || buildingPages[index] || advancePage(index, untilComplete = false)
                    } catch (failure: Throwable) {
                        // 不让预建失败拖垮会话调度器；用户真正切到该页时由 ensurePage 的检查报告。
                        Log.e(TAG, "Settings page $index prewarm failed", failure)
                        true
                    }
                },
                ready = {
                    prewarmQueuedPages[index] = false
                    if (!disposed && !builtPages.all { it }) schedulePrewarm()
                },
                discard = { reason ->
                    prewarmQueuedPages[index] = false
                    // 单个单元超过预算：保留其余排队工作与当前页面计划游标，只将后续重试让到下一帧。
                    if (reason == PrewarmStop.OVER_BUDGET) schedulePrewarm()
                },
            ))
            if (submission == PrewarmSubmission.Accepted) {
                prewarmQueuedPages[index] = true
            } else {
                break
            }
        }
    }

    /** 用户开始交互：放弃尚未执行的预建单元，交互结束后的下一次空闲再续。 */
    private fun pausePrewarm() {
        cancelPrewarmAdmission()
        prewarmer?.takeIf { it.pendingCount > 0 }?.let { queue ->
            prewarmQueuedPages.fill(false)
            queue.cancel()
        }
        schedulePrewarm()
    }

    /**
     * 观察 BilWindowDelegate 持有的 InsetsSlot：移除默认顶部 padding 让页面内容从状态栏背后滑过，
     * 左、右、下照旧缩进，底栏与导航栏行为不变。
     */
    private fun installTopInset() {
        topInsetRegistration?.close()
        topInsetRegistration = activity.observeModuleInsets(shell) { snapshot ->
            val safe = snapshot.combined(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            shell.setPadding(safe.left, 0, safe.right, safe.bottom)
            if (systemTopInset != safe.top) {
                systemTopInset = safe.top
                (header?.layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
                    params.topMargin = dp(4) + systemTopInset
                    header?.layoutParams = params
                }
                navigationRail?.let(::applyRailMargins)
                applyScrollInsets()
            }
        }
        ViewCompat.requestApplyInsets(shell)
    }

    /** 依据当前窗口尺寸切分 BottomBar / SideRail 与居中列宽，折叠屏展开与分屏切换即时收敛。 */
    private fun updateAdaptiveLayout(widthPx: Int, heightPx: Int) {
        if (widthPx <= 0 || heightPx <= 0) return
        val metrics = AdaptiveWindowLayout.classifyPx(widthPx, heightPx, density)
        val nextChromeMode = AdaptiveWindowLayout.navigationChromeMode(metrics)
        val railClearance = AdaptiveWindowLayout.sideRailClearancePx(nextChromeMode, density)
        val availableAreaPx = (widthPx - railClearance).coerceAtLeast(0)

        navigation?.let { dock ->
            val showDock = nextChromeMode == NavigationChromeMode.BOTTOM_BAR
            if (dock.isVisible != showDock) {
                dock.isVisible = showDock
                dock.isEnabled = showDock
            }
            val dockParams = dock.layoutParams as? ViewGroup.MarginLayoutParams
            if (dockParams != null && showDock) {
                val maxDockWidth = dp(AdaptiveWindowLayout.navigationDockMaxWidthDp(metrics))
                val targetWidth = minOf((widthPx - dp(64)).coerceAtLeast(0), maxDockWidth)
                if (dockParams.width != targetWidth) {
                    dockParams.width = targetWidth
                    dock.layoutParams = dockParams
                }
            }
        }

        navigationRail?.let { rail ->
            val showRail = nextChromeMode == NavigationChromeMode.SIDE_RAIL
            if (rail.isVisible != showRail) {
                rail.isVisible = showRail
                rail.isEnabled = showRail
            }
            applyRailMargins(rail)
        }

        val singleMaxWidth = AdaptiveWindowLayout.contentMaxWidthPx(metrics, density, multiColumn = false)
        val singleExtraPad = AdaptiveWindowLayout.horizontalContentPaddingPx(availableAreaPx, singleMaxWidth, 0)
        val nextContentStart = railClearance + singleExtraPad
        val nextContentEnd = singleExtraPad

        headerHorizontalStartMarginPx = nextContentStart + dp(10)
        headerHorizontalEndMarginPx = nextContentEnd + dp(10)
        header?.let(::applyHeaderMargins)

        val multiMaxWidth = AdaptiveWindowLayout.contentMaxWidthPx(metrics, density, multiColumn = true)
        val favUsablePx = (minOf(availableAreaPx, multiMaxWidth) - dp(30)).coerceAtLeast(0)
        val favUsableDp = (favUsablePx / density).toInt()
        val nextFavoriteSpanCount = AdaptiveWindowLayout.gridSpanCount(favUsableDp, minColumnWidthDp = 280, maxSpans = 2)
        val favMaxForCurrentSpans = AdaptiveWindowLayout.contentMaxWidthPx(
            metrics,
            density,
            multiColumn = nextFavoriteSpanCount >= 2
        )
        val favExtraPad = AdaptiveWindowLayout.horizontalContentPaddingPx(availableAreaPx, favMaxForCurrentSpans, 0)
        val nextFavStart = railClearance + favExtraPad
        val nextFavEnd = favExtraPad

        val layoutChanged = chromeMode != nextChromeMode ||
            contentStartPadPx != nextContentStart ||
            contentEndPadPx != nextContentEnd ||
            favoritesStartPadPx != nextFavStart ||
            favoritesEndPadPx != nextFavEnd
        val spanChanged = favoriteSpanCount != nextFavoriteSpanCount

        chromeMode = nextChromeMode
        contentStartPadPx = nextContentStart
        contentEndPadPx = nextContentEnd
        favoritesStartPadPx = nextFavStart
        favoritesEndPadPx = nextFavEnd
        favoriteSpanCount = nextFavoriteSpanCount

        if (layoutChanged) {
            applyScrollInsets()
            floatingChrome?.onContentMoved()
        }
        if (spanChanged && state != null) {
            favoriteRows.post { if (!disposed) renderFavorites() }
        }
    }

    private fun applyHeaderMargins(target: View) {
        val params = target.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val start = if (headerHorizontalStartMarginPx >= 0) headerHorizontalStartMarginPx else dp(10)
        val end = if (headerHorizontalEndMarginPx >= 0) headerHorizontalEndMarginPx else dp(10)
        val top = dp(4) + systemTopInset
        if (params.marginStart != start || params.marginEnd != end || params.topMargin != top) {
            params.marginStart = start
            params.marginEnd = end
            params.topMargin = top
            target.layoutParams = params
        }
    }

    private fun applyRailMargins(rail: AdaptiveNavigationRail) {
        val params = rail.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val start = dp(AdaptiveWindowLayout.SIDE_RAIL_OUTER_MARGIN_DP)
        val top = dp(12) + systemTopInset
        val bottom = dp(12)
        if (params.marginStart != start || params.topMargin != top || params.bottomMargin != bottom) {
            params.marginStart = start
            params.topMargin = top
            params.bottomMargin = bottom
            rail.layoutParams = params
        }
    }

    /** 两栏悬浮 chrome 的高度折算成滚动页内缩；任一侧变化只重设一次 padding。 */
    private fun applyScrollInsets() {
        val top = (if (headerInset > 0) headerInset else dp(8)) + systemTopInset
        val bottom = if (chromeMode == NavigationChromeMode.SIDE_RAIL) dp(24) else dockInset
        scrolls.forEachIndexed { index, scroll ->
            val start = if (index == 0) favoritesStartPadPx else contentStartPadPx
            val end = if (index == 0) favoritesEndPadPx else contentEndPadPx
            if (scroll.paddingStart != start || scroll.paddingTop != top ||
                scroll.paddingEnd != end || scroll.paddingBottom != bottom
            ) {
                scroll.setPaddingRelative(start, top, end, bottom)
            }
        }
    }

    /**
     * 滚动边缘溶解的覆盖度：当前页（翻页途中按页位置插值）有多少内容已经滚进栏下。
     * 淡入行程取栏占用的内缩高度——静止时内容恰好从栏下沿开始，滚过一个栏高就满覆盖。
     */
    private fun edgeCoverage(edge: GlowScrollEdge): Float =
        GlowScrollEdgePolicy.pagerCoverage(pager.pagePosition, scrolls.size) { index ->
            val scroll = scrolls[index]
            when (edge) {
                GlowScrollEdge.TOP -> GlowScrollEdgePolicy.topCoverage(scroll.scrollY, headerInset.toFloat())
                GlowScrollEdge.BOTTOM -> {
                    val child = scroll.firstChildOrNull<View>()
                    val range = if (child == null) 0 else
                        (child.height - (scroll.height - scroll.paddingTop - scroll.paddingBottom)).coerceAtLeast(0)
                    GlowScrollEdgePolicy.bottomCoverage(scroll.scrollY, range, dockInset.toFloat())
                }
            }
        }

    /** 顶栏三枚图标的前景加强：原色取自安装时的 tint，0 档还原原对象。 */
    private fun toolbarForeground(icons: List<ImageView>): (Float) -> Unit {
        val originals = icons.map { it.imageTintList }
        var applied = 0
        return { boost ->
            val step = (boost.coerceIn(0f, 1f) * 32f).roundToInt()
            if (step != applied) {
                applied = step
                icons.forEachIndexed { index, icon ->
                    val original = originals[index]
                    icon.imageTintList = if (step == 0 || original == null) original
                        else ColorStateList.valueOf(GlowLegibilityPolicy.foreground(original.defaultColor, step / 32f))
                }
            }
        }
    }

    /** 顶部悬浮栏当前高度（px）；搜索定位要避开它，未布置或回退布局为 0。 */
    /** 滚动页顶端到顶部悬浮栏下沿（+8dp）的距离；页面层铺到窗口顶端，含状态栏高度。 */
    internal val currentHeaderInset: Int get() = headerInset + systemTopInset

    internal fun edit(operation: SettingsFavoritesRepository.Edit, after: (Boolean) -> Unit) {
        if (disposed || editing || state?.canWrite != true) return
        editing = true
        manageButton?.isEnabled = false
        afterEdit = after
        SettingsFavoritesRepository.edit(activity.applicationContext, operation, this)
    }

    override fun onFavoritesResult(result: SettingsFavoritesRepository.Result) {
        if (disposed || activity.isFinishing || activity.isDestroyed) return
        state = result.state
        val success = result.saved
        if (success == null) {
            renderFavorites()
            schedulePageRestore(0)
        } else {
            editing = false
            renderFavorites()
            val after = afterEdit
            afterEdit = null
            after?.invoke(success)
            if (!success) activity.toast(activity.getString(R.string.settings_favorites_save_failed))
        }
    }

    private fun userNavigated() {
        pausePrewarm()
        navigationChanged()
    }

    private fun renderFavorites() {
        peerDisposers.forEach { it() }; peerDisposers.clear()
        favoriteRows.removeAllViews()
        val snapshot = state
        manageButton?.isEnabled = snapshot != null && !editing
        val ids = snapshot?.ids.orEmpty()
        if (snapshot == null || !snapshot.canWrite || ids.isEmpty()) {
            favoriteRows.addView(TextView(activity).apply {
                text = activity.getString(when {
                    snapshot == null -> R.string.settings_favorites_loading
                    !snapshot.canWrite -> R.string.settings_favorites_unavailable
                    else -> R.string.settings_favorites_empty
                })
                textSize = 15f; textColor = activity.getColor(R.color.colorTextGray)
                setPadding(dp(18), dp(28), dp(18), dp(28))
            })
            return
        }
        val columns = favoriteSpanCount.coerceIn(1, 2)
        val rows = ArrayList<LinearLayout>((ids.size + columns - 1) / columns)
        val rowGap = dp(10)
        ids.forEachIndexed { index, id ->
            val entry = entries.singleOrNull { it.id == id }
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                background = activity.skinCardBackground(activity.monetColors.surfaceVariant, 18f)
            }
            if (entry != null && store.descriptor(id)?.directToggle == true) {
                val peer = MaterialSwitch(activity, null).apply {
                    text = entry.title; textSize = 15f; isAllCaps = false
                    isSingleLine = false; maxLines = 3
                    minHeight = dp(48)
                    textColor = activity.getColor(R.color.colorTextGray)
                }
                var syncing = false
                fun sync() {
                    syncing = true
                    try {
                        val finalState = store.state(id)
                        peer.isChecked = finalState.checked
                        peer.alpha = if (finalState.enabled) 1f else .45f
                        peer.isEnabled = finalState.enabled
                    }
                    finally { syncing = false }
                }
                sync()
                peerDisposers += store.observe(id) { sync() }
                peer.setOnCheckedChangeListener { _, checked ->
                    if (!syncing) {
                        try {
                            if (store.state(id).enabled) activity.requestFavoriteSetting(id, checked, peer)
                        } finally { sync() }
                    }
                }
                card.addView(peer, LinearLayout.LayoutParams(-1, -2))
            } else {
                if (entry != null) {
                    card.foreground = activity.selfRippleBackground(18f)
                    card.isClickable = true
                    card.isFocusable = true
                    card.setOnClickListener {
                        activity.collectSettingsSearchTargets().firstOrNull { id in it.settingIds }
                            ?.let { activity.revealSettingsSearchTarget(it) }
                    }
                } else {
                    activity.enablePassiveElasticCard(card, 18f)
                }
                card.addView(TextView(activity).apply {
                    text = entry?.title ?: activity.getString(R.string.settings_favorites_missing, id)
                    textSize = 15f; textColor = activity.getColor(R.color.colorTextGray)
                    minHeight = dp(48); gravity = Gravity.CENTER_VERTICAL
                    isClickable = false
                    isFocusable = false
                })
            }
            if (columns <= 1) {
                favoriteRows.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowGap })
            } else {
                val rowIndex = index / columns
                val colIndex = index % columns
                val row = if (colIndex == 0) {
                    LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.TOP
                        clipChildren = false
                        clipToPadding = false
                    }.also { created ->
                        rows += created
                        favoriteRows.addView(created, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowGap })
                    }
                } else {
                    rows[rowIndex]
                }
                row.addView(card, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    marginStart = if (colIndex > 0) rowGap else 0
                })
            }
        }
        if (columns > 1 && ids.size % columns != 0) {
            rows.lastOrNull()?.addView(
                Space(activity),
                LinearLayout.LayoutParams(0, 0, 1f).apply { marginStart = rowGap }
            )
        }
        activity.styleHomeControls(favoriteRows)
    }

    internal fun pageRoot(index: Int): ViewGroup = contents[index]

    internal fun ensurePage(index: Int) {
        if (disposed || builtPages[index] || buildingPages[index]) return
        advancePage(index, untilComplete = true)
    }

    /** 已开始页面的每个单元耗时（纳秒，最后一项是收尾）；页面未完成时为空。仅供验收。 */
    internal fun pageUnitNanos(index: Int): List<Long> = unitNanos[index].orEmpty()

    /**
     * 推进一页的构建。预建每次只推进一个单元；切页、搜索定位、收藏跳转需要整页时补完剩余步骤并收尾，
     * 与未拆分前顺序一致。页面只有完成收尾后才记为 built（对用户可见的页面总是完整的）。
     */
    private fun advancePage(index: Int, untilComplete: Boolean): Boolean {
        check(failedPages[index] == null) { "Page construction failed; recreate its session before retrying" }
        buildingPages[index] = true
        try {
            val plan = plans[index] ?: planPage(index, contents[index]).also { plans[index] = it }
            if (untilComplete) plan.complete() else plan.advance()
            if (!plan.isComplete) return false
            builtPages[index] = true
            unitNanos[index] = plan.stepNanos.toList()
            plans[index] = null
            schedulePageRestore(index)
            skinPositionChanged()
            return true
        } catch (failure: Throwable) {
            failedPages[index] = failure.javaClass.name
            throw failure
        } finally { buildingPages[index] = false }
    }

    fun revealPageFor(view: View): NestedScrollView? {
        val index = contents.indexOfFirst { root ->
            var ancestor: View? = view
            while (ancestor != null && ancestor !== root) ancestor = ancestor.parent as? View
            ancestor === root
        }
        if (index < 0) return null
        ensurePage(index)
        cancelPageRestore(index)
        revealingPage = true
        try { pager.selectPage(index, false) } finally { revealingPage = false }
        return scrolls[index]
    }

    fun saveState(out: Bundle) {
        out.putInt("settings_home_page", pager.selectedPage)
        scrolls.forEachIndexed { index, scroll -> out.putInt("settings_home_scroll_$index",
            scrollRestore.savedOffset(index, scroll.scrollY)) }
    }

    private fun cancelPageRestore(index: Int) {
        restoreListeners[index]?.let(scrolls[index]::removeOnLayoutChangeListener)
        restoreListeners[index] = null
        scrollRestore.userInput(index)
    }

    private fun schedulePageRestore(index: Int) {
        if (disposed) return
        val ticket = scrollRestore.prepare(index) ?: return
        val scroll = scrolls[index]
        restoreListeners[index]?.let(scroll::removeOnLayoutChangeListener)
        val listener = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(view: View, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int) {
                scroll.removeOnLayoutChangeListener(this)
                if (restoreListeners[index] === this) restoreListeners[index] = null
                if (!disposed) scrollRestore.consume(ticket)?.let { scroll.scrollTo(0, it) }
            }
        }
        restoreListeners[index] = listener
        scroll.addOnLayoutChangeListener(listener)
        scroll.requestLayout()
    }

    fun dispose() {
        disposed = true
        cancelPrewarmAdmission()
        prewarmQueuedPages.fill(false)
        topInsetRegistration?.close()
        topInsetRegistration = null
        shell.removeOnAttachStateChangeListener(prewarmAttachment)
        ModuleMemoryPressureHub.removeListener(pressureListener)
        prewarmer?.let { queue -> runCatching { queue.close() } }
        prewarmer = null
        plans.fill(null)
        restoreListeners.indices.forEach { index ->
            restoreListeners[index]?.let(scrolls[index]::removeOnLayoutChangeListener)
            restoreListeners[index] = null
        }
        scrollRestore.close()
        scrolls.forEach { it.onScrollPositionChanged = null }
        floatingChrome?.dispose()
        floatingChrome = null
        textChain?.dispose()
        textChain = null
        peerDisposers.forEach { it() }; peerDisposers.clear()
        stretches.forEach(finishStretch); stretches.clear()
        pager.onPageSelected = {}
        pager.onPositionChanged = {}
        navigation?.dispose()
        navigation = null
        navigationRail?.dispose()
        navigationRail = null
        pager.onMotionStarted = {}
        pager.onUserInteraction = {}
        afterEdit = null
    }
}

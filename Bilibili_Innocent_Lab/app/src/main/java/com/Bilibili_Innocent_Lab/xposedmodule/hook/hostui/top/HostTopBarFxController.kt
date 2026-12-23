// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.top

import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostChromeColors
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostDockClearanceReader
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostChromeTheme
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostChromeArtwork
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostDockLayer
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostGlowView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostListTopAnchorGuard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostPreDrawCancelGuard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostRecyclerAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostSwipeRefreshGuard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostSwipeRefreshOffsetTracker
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostSurfaceScope
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostSurfaceStyle
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostTouchGlowBinding
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostViewResourceNames
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.background.HostBackgroundPreset
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.HostChromeAppearance

import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.HostChromeAttachments
import android.annotation.SuppressLint
import android.graphics.Outline
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookLog
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import io.github.jichuo1.meguviz.android.extensions.AndroidVersion
import io.github.jichuo1.meguviz.android.extensions.parentOrNull
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** 宿主顶栏视觉增强配置 */
internal data class HostTopBarFxConfig(
    val liquidGlass: Boolean = true,
    val touchGlow: Boolean = true,
    val appearance: HostChromeAppearance = HostChromeAppearance(),
    val backgroundPreset: HostBackgroundPreset = HostBackgroundPreset.OFF
)

/** 保留原生分类与搜索区；引擎表面、触控柔光、收岛和状态栏融合分别装配。 */
internal object HostTopBarFxController {

    private const val BAR_HEIGHT_DP = 44f
    private const val MARGIN_H_DP = 16f
    private const val MARGIN_V_DP = 6f
    private const val PADDING_H_DP = 8f

    private val attachments = HostChromeAttachments()
    private val attachedRoots = Collections.newSetFromMap(WeakHashMap<ViewGroup, Boolean>())
    private val refreshOffsetTracker = HostSwipeRefreshOffsetTracker()

    internal data class TopBarHierarchy(
        val topBarDock: ViewGroup,
        val searchRow: View? = null,
        val tabContainer: ViewGroup? = null,
        val searchIconView: View? = null
    )

    fun attach(
        root: ViewGroup,
        fragment: Any?,
        config: HostTopBarFxConfig,
        searchFieldName: String? = null,
        onApplied: () -> Unit = {},
        onMissing: () -> Unit = {},
        onError: (Throwable) -> Unit = { ModernHookLog.error("[BIL] 顶栏装配失败", it) }
    ) {
        if (!config.liquidGlass && !config.touchGlow) return
        attachments.post(root, { attachInternal(root, fragment, config, searchFieldName) },
            onApplied, onMissing, onError)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachInternal(
        root: ViewGroup,
        fragment: Any?,
        config: HostTopBarFxConfig,
        searchFieldName: String?
    ): Boolean {
        if (root in attachedRoots) return true
        val hierarchy = locateTopBarHierarchy(root, fragment, searchFieldName) ?: return false
        val topBarDock = hierarchy.topBarDock
        if (!topBarDock.isAttachedToWindow || topBarDock.width <= 0 || topBarDock.height <= 0) return false
        if (!config.liquidGlass) {
            if (config.touchGlow) HostTouchGlowBinding.attach(topBarDock)
            attachedRoots.add(root)
            return true
        }
        fun liveDensity(): Float = topBarDock.resources.displayMetrics.density
        fun liveBarHeight(d: Float = liveDensity()): Int = (BAR_HEIGHT_DP * d).roundToInt()
        fun liveMarginV(d: Float = liveDensity()): Int = (MARGIN_V_DP * d).roundToInt()
        fun liveTopPadding(d: Float = liveDensity()): Int = liveBarHeight(d) + liveMarginV(d) * 2

        val context = topBarDock.context
        val initialDensity = liveDensity()
        val theme = HostChromeTheme(context)
        val colors = theme.read()
        val palette = colors.palette()

        val barHeight = liveBarHeight(initialDensity)
        val marginH = capsuleMarginPx(topBarDock, initialDensity)
        val marginV = liveMarginV(initialDensity)

        // 1. 悬浮胶囊几何形态与 Liquid Glass 外壳背景
        val backdrop = if (config.liquidGlass) HostSurfaceScope(topBarDock, colors, appearance = config.appearance) else null
        var materialColors = colors

        fun updateSurfaceDrawable(force: Boolean = false, current: HostChromeColors = theme.read()) {
            if (!config.liquidGlass) return
            backdrop?.updatePalette(current)
            if (force || backdrop?.owns(topBarDock) != true || current != materialColors) {
                backdrop?.floating(topBarDock, current.dark, BAR_HEIGHT_DP / 2f)
            }
        }
        if (config.liquidGlass) {
            val lp = topBarDock.layoutParams
            if (lp != null) {
                lp.height = barHeight
                if (lp is ViewGroup.MarginLayoutParams) {
                    lp.leftMargin = marginH
                    lp.rightMargin = marginH
                    lp.topMargin = marginV
                    lp.bottomMargin = marginV
                }
                topBarDock.layoutParams = lp
            }

            topBarDock.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    if (view.width > 0 && view.height > 0) {
                        outline.setRoundRect(0, 0, view.width, view.height, view.height / 2f)
                    }
                }
            }
            topBarDock.clipToOutline = true
            topBarDock.elevation = 0f

            updateSurfaceDrawable(force = true)
        }

        // 2. 触控柔光图层 (放在顶栏最底层)
        var glowView: HostGlowView? = null
        if (config.touchGlow) {
            val glow = HostGlowView(
                context = context,
                highlightColor = palette.primary,
                density = initialDensity,
                maximumTravel = 4f * initialDensity
            )
            glowView = glow
            topBarDock.addView(
                glow,
                0,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )

            val touchForwarder = View.OnTouchListener { _, event ->
                HostThreadGuard.call("host.top.touch", false) {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                            glow.updateGesture(
                                press = 1f,
                                offsetX = 0f,
                                offsetY = 0f,
                                centerX = event.x,
                                centerY = event.y,
                                barWidth = topBarDock.width,
                                barHeight = topBarDock.height
                            )
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            glow.resetGestureState()
                        }
                    }
                    false // 绝不拦截事件，完全放行给原生 Tab 与滚动
                }
            }
            topBarDock.setOnTouchListener(touchForwarder)
            hierarchy.tabContainer?.setOnTouchListener(touchForwarder)
        }

        // 3. 将顶栏配置为浮动在视频流上方的 Overlay 图层，视频流撑满整页不被挤压
        configureOverlayConstraints(topBarDock, barHeight, marginH, marginV, initialDensity)

        // A long strip fades at the action divider (or the capsule end) and keeps native scrolling.
        // Attached first where this creates the centering: dropping to a short strip should hand the
        // padding back before the centering reads it as the host's own.
        var tabCentering: HostTopTabCenteringBinding? = null
        val tabFade = NativeTopTabsEdgeFade.attach(topBarDock, hierarchy.tabContainer) { tabCentering?.owning == true }
        // A short native strip centers against the whole capsule, including its action area.
        // Standard measurement keeps the native tab hit boxes and underline in the same coordinates.
        tabCentering = NativeTopTabsCentering.attach(topBarDock, hierarchy.tabContainer)

        // 4. 周期性清理与对齐调度
        val initialTopPadding = barHeight + marginV * 2
        val parent = topBarDock.parent as? ViewGroup
        val viewPager = (if (parent != null) findViewPager(parent) else null) ?: findViewPager(root)
        val pageActions = HostTopIslandPageActions(root, viewPager)
        val island = if (config.liquidGlass) {
            HostTopIslandBinding.attach(topBarDock, hierarchy.tabContainer, initialDensity, glowView, backdrop,
                palette.primary, pageActions)
        } else null

        // 5. 顶部状态栏融合带：内容一路上延到窗口顶边，在顶栏之下铺一层渐渐消隐的实时模糊
        fun attachFusionIfReady(currentColors: HostChromeColors, currentTopPadding: Int, currentDensity: Float): HostTopFusionBinding? {
            if (!config.liquidGlass || parent == null) return null
            return HostTopFusionBinding.attach(
                container = parent,
                pager = viewPager,
                pageActions = pageActions,
                backdrop = backdrop,
                basePadding = currentTopPadding,
                density = currentDensity,
                statusBarInset = resolveStatusBarInset(root),
                palette = currentColors.palette(),
                isDark = currentColors.dark,
                preserveHostArtwork = config.backgroundPreset == HostBackgroundPreset.OFF && currentColors.garbAccent != null,
                wallpaper = config.backgroundPreset != HostBackgroundPreset.OFF
            )
        }
        var fusion: HostTopFusionBinding? = attachFusionIfReady(colors, initialTopPadding, initialDensity)
        // 无融合带（如合法分屏/小窗 statusBarInset == 0）时，顶栏依然悬浮在 ViewPager 上方；
        // 必须在预绘制守住列表 paddingTop 与首项锚点，并配熔断器防止宿主持续改写导致取消绘制死循环。
        var fallbackListRef: WeakReference<View>? = null
        val fallbackAnchorGuard = HostListTopAnchorGuard()
        val fallbackCancelGuard = HostPreDrawCancelGuard()
        val fallbackRefreshGuard = HostSwipeRefreshGuard()

        // 换肤可以不重建、不改变尺寸；在现有绘制帧同步颜色，不依赖布局清理触发。
        fun refreshTheme(current: HostChromeColors = theme.read()) {
            updateSurfaceDrawable(current = current)
            if (current != materialColors) {
                glowView?.recolor(current.accent)
                island?.updateMaterial(current)
                materialColors = current
            }
            fusion?.refreshMaterial(current,
                preserveHostArtwork = config.backgroundPreset == HostBackgroundPreset.OFF && current.garbAccent != null,
                wallpaper = config.backgroundPreset != HostBackgroundPreset.OFF)
        }
        val artifacts = HostTopBarArtifactBinding(topBarDock)
        // 首页搜索区的主视觉在 Fragment 外；跟随宿主时保留装扮图及其原生底色。
        // 只在模块背景接管页面时剥离，个人中心 main_top_bg_imageview 始终保留原画。
        val headId = context.resources.getIdentifier("main_top_bg", "id", context.packageName)
        val headArtwork = if (headId != 0) root.rootView.findViewById<View>(headId) else null
        var materialThemeReadAt = 0L
        val materialPreDraw = ViewTreeObserver.OnPreDrawListener { HostThreadGuard.call("host.top.material.predraw", true) {
            val now = SystemClock.uptimeMillis()
            val current = if (materialThemeReadAt == 0L || now - materialThemeReadAt >= 250L) {
                materialThemeReadAt = now
                theme.read()
            } else {
                materialColors
            }
            artifacts.clear(current)
            if (config.backgroundPreset != HostBackgroundPreset.OFF && current.garbAccent != null) headArtwork?.let {
                HostChromeArtwork.clear(it)
                (it.parent as? View)?.let { head -> if (head.background != null) head.background = null }
            }
            refreshTheme(current)
            if (fusion == null && topBarDock.isShown) {
                val targetDensity = liveDensity()
                val targetPadding = liveTopPadding(targetDensity)
                val list = pageActions.visibleList()
                if (fallbackListRef?.get() !== list) {
                    fallbackListRef = list?.let(::WeakReference)
                    fallbackAnchorGuard.clear()
                    if (list != null) fallbackAnchorGuard.armIfEmpty(list)
                }
                if (list != null && list.paddingTop != targetPadding) {
                    val targetHash = System.identityHashCode(list)
                    if (!fallbackCancelGuard.isSuppressed(now, targetHash, targetPadding)) {
                        val wasAtTop = !list.canScrollVertically(-1)
                        applyScrollPadding(list, targetPadding, targetDensity, targetPadding)
                        if (list.paddingTop == targetPadding) {
                            if (wasAtTop) fallbackAnchorGuard.arm(list)
                            when (fallbackCancelGuard.record(now, targetHash, targetPadding)) {
                                HostPreDrawCancelGuard.Decision.ALLOW_CANCEL -> return@call false
                                HostPreDrawCancelGuard.Decision.TRIPPED_NOW -> {
                                    fallbackAnchorGuard.clear()
                                    ModernHookLog.info("[BIL] 顶栏无融合带内边距保护熔断：宿主持续改写 paddingTop，临时放行绘制")
                                }
                                HostPreDrawCancelGuard.Decision.SUPPRESSED -> Unit
                            }
                        }
                    }
                }
                fallbackRefreshGuard.sync(
                    refresh = pageActions.refreshFor(list),
                    atTop = list?.canScrollVertically(-1) != true,
                    shift = targetPadding
                ) { refresh, shift, ts -> alignSwipeRefresh(refresh, shift, targetDensity, shift, ts) }
                if (list != null && fallbackAnchorGuard.step(list)) {
                    val targetHash = System.identityHashCode(list)
                    when (fallbackCancelGuard.record(now, targetHash, targetPadding)) {
                        HostPreDrawCancelGuard.Decision.ALLOW_CANCEL -> return@call false
                        HostPreDrawCancelGuard.Decision.TRIPPED_NOW -> {
                            fallbackAnchorGuard.clear()
                            ModernHookLog.info("[BIL] 顶栏无融合带首项锚定熔断：宿主持续改写列表位置，临时放行绘制")
                        }
                        HostPreDrawCancelGuard.Decision.SUPPRESSED -> Unit
                    }
                }
            }
            true
        } }
        var materialObserver: ViewTreeObserver? = null
        fun observeMaterial() {
            val observer = topBarDock.viewTreeObserver
            if (materialObserver === observer && observer.isAlive) return
            materialObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(materialPreDraw)
            if (observer.isAlive) {
                observer.addOnPreDrawListener(materialPreDraw)
                materialObserver = observer
            }
        }

        var pageChangeLease: AutoCloseable? = if (viewPager != null) {
            setupViewPagerPageChangeListener(
                viewPager,
                { fusion?.scrollPadding ?: liveTopPadding() },
                { fusion?.spinnerTravelBase ?: liveTopPadding() }
            )
        } else null

        var sanitizePosted = false
        val sanitizeRunnable = Runnable { HostThreadGuard.run("host.top.sanitize") {
            sanitizePosted = false
            if (!topBarDock.isAttachedToWindow) return@Runnable
            // 旋转、分屏、折叠屏展开或密度变化后实时读取 displayMetrics.density 并刷新边距与高度。
            val currentDensity = liveDensity()
            val currentBarHeight = liveBarHeight(currentDensity)
            val currentMarginV = liveMarginV(currentDensity)
            val currentTopPadding = currentBarHeight + currentMarginV * 2
            val currentMarginH = capsuleMarginPx(topBarDock, currentDensity)
            (topBarDock.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                if (lp.height != currentBarHeight ||
                    lp.leftMargin != currentMarginH || lp.rightMargin != currentMarginH ||
                    lp.marginStart != currentMarginH || lp.marginEnd != currentMarginH ||
                    lp.topMargin != currentMarginV || lp.bottomMargin != currentMarginV
                ) {
                    lp.height = currentBarHeight
                    lp.leftMargin = currentMarginH
                    lp.rightMargin = currentMarginH
                    lp.marginStart = currentMarginH
                    lp.marginEnd = currentMarginH
                    lp.topMargin = currentMarginV
                    lp.bottomMargin = currentMarginV
                    topBarDock.layoutParams = lp
                }
            }
            if (fusion == null) {
                fusion = attachFusionIfReady(theme.read(), currentTopPadding, currentDensity)
                if (fusion != null) {
                    fallbackListRef = null
                    fallbackAnchorGuard.clear()
                    fallbackCancelGuard.reset()
                    fallbackRefreshGuard.clear()
                }
            }
            configureOverlayConstraints(topBarDock, currentBarHeight, currentMarginH, currentMarginV, currentDensity)
            stripTopBarArtifacts(topBarDock, isRoot = true)
            alignTopBarContent(topBarDock, currentDensity)
            tabFade?.sync()
            tabCentering?.sync()
            refreshTheme()
            island?.sync()
            fusion?.updateMetrics(currentTopPadding, currentDensity, resolveStatusBarInset(root))
            fusion?.sync()
            val vp = (if (parent != null) findViewPager(parent) else null) ?: findViewPager(root)
            if (vp != null) {
                applyScrollPadding(
                    vp,
                    fusion?.scrollPadding ?: currentTopPadding,
                    currentDensity,
                    fusion?.spinnerTravelBase ?: currentTopPadding
                )
            }
            backdrop?.revalidate(vp)
        } }

        val requestSanitization = {
            if (!sanitizePosted && topBarDock.isAttachedToWindow) {
                sanitizePosted = true
                topBarDock.postOnAnimation(sanitizeRunnable)
            }
        }
        requestSanitization()

        var lastWidth = 0
        var lastHeight = 0
        var lastDensity = initialDensity
        topBarDock.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            HostThreadGuard.run("host.top.layout") {
                val w = right - left
                val h = bottom - top
                val currentDensity = liveDensity()
                if (w > 0 && h > 0 && (w != lastWidth || h != lastHeight || currentDensity != lastDensity)) {
                    lastWidth = w
                    lastHeight = h
                    lastDensity = currentDensity
                    requestSanitization()
                }
            }
        }

        // 5. 实时透镜生命周期绑定
        topBarDock.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = HostThreadGuard.run("host.top.attach") {
                val vp = (if (topBarDock.parent != null) findViewPager(topBarDock.parent as ViewGroup) else null) ?: findViewPager(root)
                backdrop?.attach(topBarDock, vp)
                if (pageChangeLease == null && vp != null) {
                    pageChangeLease = setupViewPagerPageChangeListener(
                        vp,
                        { fusion?.scrollPadding ?: liveTopPadding() },
                        { fusion?.spinnerTravelBase ?: liveTopPadding() }
                    )
                }
                updateSurfaceDrawable(force = true)
                observeMaterial()
                requestSanitization()
            }

            override fun onViewDetachedFromWindow(v: View) = HostThreadGuard.run("host.top.detach") {
                sanitizePosted = false
                topBarDock.removeCallbacks(sanitizeRunnable)
                pageChangeLease?.close()
                pageChangeLease = null
                backdrop?.detach()
                materialObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(materialPreDraw)
                materialObserver = null
                fallbackListRef = null
                fallbackAnchorGuard.clear()
                fallbackCancelGuard.reset()
                fallbackRefreshGuard.clear()
                glowView?.resetGestureState()
            }
        })
        if (topBarDock.isAttachedToWindow) {
            backdrop?.attach(topBarDock, viewPager)
            observeMaterial()
        }
        attachedRoots.add(root)
        return true
    }

    /** 胶囊左右边距按父布局宽度取：手机保持 16dp，超宽窗口限宽居中。 */
    private fun capsuleMarginPx(topBarDock: ViewGroup, density: Float): Int {
        val parent = topBarDock.parentOrNull()
        val parentWidth = parent?.width?.takeIf { it > 0 } ?: topBarDock.resources.displayMetrics.widthPixels
        val available = parentWidth - (parent?.paddingLeft ?: 0) - (parent?.paddingRight ?: 0)
        val side = parent?.let(HostDockClearanceReader::sideDp) ?: 0f
        return (HostTopCapsuleWidthPolicy.marginDp(available / density, MARGIN_H_DP, side) * density).roundToInt()
    }

    /** 剥离官方分割线与背景 View，但严格保留原版下划线指示器和文字 */
    fun stripTopBarArtifacts(view: View, isRoot: Boolean = true) {
        if (view is HostDockLayer || view is HostGlowView) return

        // 核心保护：官方下划线指示条绝对不清除背景、绝对不隐藏！
        if (isUnderlineIndicator(view)) {
            if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
            if (view.alpha != 1f) view.alpha = 1f
            return
        }

        // 顶栏本身保留 Liquid Glass 背景，其余所有非指示器子 View 的背景/前景一律清空（与底栏 stripAllHostArtifacts 完全一致）
        if (!isRoot) {
            if (view.background != null) {
                view.background = null
            }
            if (view.foreground != null) {
                view.foreground = null
            }
            (view as? FrameLayout)?.foreground = null
        }

        val id = view.id
        val resName = resourceName(view, id).lowercase()

        // 隐藏分割线
        val vh = runCatching { view.height }.getOrDefault(0)
        val h = if (vh > 0) vh else view.layoutParams?.height ?: 0
        if (resName.contains("divider") || (view !is ViewGroup && h in 1..4 && !isUnderlineIndicator(view))) {
            if (view.visibility != View.GONE) view.visibility = View.GONE
            if (view.alpha != 0f) view.alpha = 0f
            if (view.layoutParams?.height != 0) view.layoutParams?.height = 0
            return
        }

        // 隐藏纯色底图或装饰背景
        if (HostChromeArtwork.isBackdrop(resName) || resName.contains("tabs_bg") || (resName.contains("bg") && view !is ViewGroup)) {
            if (view.visibility != View.GONE) view.visibility = View.GONE
            if (view.alpha != 0f) view.alpha = 0f
            (view as? ImageView)?.setImageDrawable(null)
            return
        }

        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                stripTopBarArtifacts(view.getChildAt(i), isRoot = false)
            }
        }
    }

    /**
     * 判断指定 View 是否为官方原版的 Tab 下划线指示器。
     */
    fun isUnderlineIndicator(view: View): Boolean {
        val id = runCatching { view.id }.getOrDefault(View.NO_ID)
        val name = resourceName(view, id).lowercase()
        if (name.contains("indicator") || name.contains("underline") ||
            name.contains("tab_line") || name.contains("strip_line") ||
            name.contains("cursor") || name.contains("sliding_line")
        ) {
            return true
        }

        val lp = view.layoutParams
        val vh = runCatching { view.height }.getOrDefault(0)
        val vw = runCatching { view.width }.getOrDefault(0)
        val h = if (vh > 0) vh else lp?.height ?: 0
        val w = if (vw > 0) vw else lp?.width ?: 0
        val density = runCatching { view.resources.displayMetrics.density }.getOrDefault(3f)
        val maxHeight = (6f * density).roundToInt()
        val maxWidth = (120f * density).roundToInt()

        if (h in 1..maxHeight && w in 1..maxWidth) {
            return true
        }

        val parent = runCatching { view.parent as? ViewGroup }.getOrNull()
        if (parent != null) {
            val parentName = parent.javaClass.simpleName.lowercase()
            if (parentName.contains("tabstrip") || parentName.contains("sliding") || parentName.contains("tablayout")) {
                val pw = runCatching { parent.width }.getOrDefault(0)
                if (h in 1..maxHeight && (w <= 0 || pw == 0 || w < pw * 0.7f)) {
                    return true
                }
            }
        }
        return false
    }

    /** 适度内嵌水平边距，并确保所有 Tab 在胶囊内严格上下垂直居中 */
    fun alignTopBarContent(topBarDock: ViewGroup, density: Float) {
        val paddingH = (PADDING_H_DP * density).roundToInt()
        if (topBarDock.paddingLeft != paddingH || topBarDock.paddingRight != paddingH) {
            topBarDock.setPadding(paddingH, 0, paddingH, 0)
        }
        topBarDock.clipToPadding = false

        val barHeight = topBarDock.height.takeIf { it > 0 } ?: (BAR_HEIGHT_DP * density).roundToInt()
        val defaultTabH = (36f * density).roundToInt()

        // 核心修复：通过硬件平移将所有子视图在胶囊内严格上下垂直居中，使所有 Tab 的文字水平基线绝对对称
        for (i in 0 until topBarDock.childCount) {
            val child = topBarDock.getChildAt(i)
            if (child is HostDockLayer || child is HostGlowView) continue

            val ch = if (child.height > 0) child.height else child.layoutParams?.height ?: 0
            val targetOffset = if (ch in 1 until barHeight) {
                (barHeight - ch) / 2f
            } else if (ch <= 0) {
                (barHeight - defaultTabH) / 2f
            } else {
                0f
            }
            if (child.translationY != targetOffset && targetOffset > 0f) {
                child.translationY = targetOffset
            }
        }
    }

    /**
     * 将顶栏配置为独立于视频卡片的上一层 Overlay，让视频流撑满整页不被挤占位置。
     */
    internal fun configureOverlayConstraints(
        topBarDock: ViewGroup,
        barHeight: Int,
        marginH: Int,
        marginV: Int,
        density: Float
    ) {
        val parent = topBarDock.parent as? ViewGroup ?: return
        if (!parent.javaClass.simpleName.contains("ConstraintLayout")) return
        val viewPager = findViewPager(parent) ?: return

        val PARENT_ID = 0
        val UNSET = -1

        // 1. 设置 topBarDock 约束：居中浮动于 ConstraintLayout 顶部，固定高度与边距
        val tabsLp = topBarDock.layoutParams
        if (tabsLp is ViewGroup.MarginLayoutParams) {
            val curTopToTop = getConstraintInt(tabsLp, "topToTop")
            val curTopToBottom = getConstraintInt(tabsLp, "topToBottom")
            val curBottomToBottom = getConstraintInt(tabsLp, "bottomToBottom")
            val needUpdate = curTopToTop != PARENT_ID ||
                curTopToBottom != UNSET ||
                curBottomToBottom != UNSET ||
                tabsLp.height != barHeight ||
                tabsLp.leftMargin != marginH ||
                tabsLp.rightMargin != marginH ||
                tabsLp.marginStart != marginH ||
                tabsLp.marginEnd != marginH ||
                tabsLp.topMargin != marginV
            if (needUpdate) {
                tabsLp.height = barHeight
                tabsLp.leftMargin = marginH
                tabsLp.rightMargin = marginH
                tabsLp.marginStart = marginH
                tabsLp.marginEnd = marginH
                tabsLp.topMargin = marginV
                setConstraintInt(tabsLp, "topToTop", PARENT_ID)
                setConstraintInt(tabsLp, "topToBottom", UNSET)
                setConstraintInt(tabsLp, "bottomToTop", UNSET)
                setConstraintInt(tabsLp, "bottomToBottom", UNSET)
                setConstraintInt(tabsLp, "startToStart", PARENT_ID)
                setConstraintInt(tabsLp, "endToEnd", PARENT_ID)
                topBarDock.layoutParams = tabsLp
            }
        }

        // 2. 将 primary_multi_page_layout 内部的 ViewPager 约束展开为撑满整页（让视频卡片不再被顶栏挤压占位）
        val pagerLp = viewPager.layoutParams
        if (pagerLp is ViewGroup.MarginLayoutParams) {
            val curTopToTop = getConstraintInt(pagerLp, "topToTop")
            val curTopToBottom = getConstraintInt(pagerLp, "topToBottom")
            val curBottomToBottom = getConstraintInt(pagerLp, "bottomToBottom")
            val needUpdate = curTopToTop != PARENT_ID ||
                curTopToBottom != UNSET ||
                curBottomToBottom != PARENT_ID ||
                pagerLp.height != 0
            if (needUpdate) {
                pagerLp.height = 0 // MATCH_CONSTRAINT
                setConstraintInt(pagerLp, "topToTop", PARENT_ID)
                setConstraintInt(pagerLp, "topToBottom", UNSET)
                setConstraintInt(pagerLp, "bottomToTop", UNSET)
                setConstraintInt(pagerLp, "bottomToBottom", PARENT_ID)
                setConstraintInt(pagerLp, "startToStart", PARENT_ID)
                setConstraintInt(pagerLp, "endToEnd", PARENT_ID)
                viewPager.layoutParams = pagerLp
            }
        }

        // 3. 提升顶栏 Z 轴深度并置于最前，使其作为独立 Overlay 悬浮于视频流图层之上
        topBarDock.bringToFront()
        val targetZ = 10f * density
        if (topBarDock.translationZ != targetZ) {
            topBarDock.translationZ = targetZ
        }

        if (parent.clipChildren) parent.clipChildren = false
        if (parent.clipToPadding) parent.clipToPadding = false
    }

    internal fun setConstraintInt(lp: Any, fieldName: String, value: Int) {
        runCatching {
            KavaMemberLookup.fieldOrNull(lp.javaClass, fieldName, includeSuperclasses = true)?.setInt(lp, value)
        }
    }

    private fun getConstraintInt(lp: Any, fieldName: String): Int {
        return runCatching {
            KavaMemberLookup.fieldOrNull(lp.javaClass, fieldName, includeSuperclasses = true)?.getInt(lp) ?: -1
        }.getOrDefault(-1)
    }

    /**
     * 状态栏高度（像素）。只要窗口 `insets != null` 即完全信任 `maxOf(statusBars.top, displayCutout.top)`
     * （允许分屏下屏或自由小窗下合法为 0，不再误回退 `status_bar_height` 导致假顶栏留白）；
     * 只有 `insets == null` 时才保守回退系统尺寸或 24dp。
     */
    private fun resolveStatusBarInset(root: View): Int {
        val insets = ViewCompat.getRootWindowInsets(root)
        if (insets != null) {
            val statusTop = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            // 冷启动开屏页会暂时隐藏状态栏导致 getInsets(statusBars).top == 0；
            // getInsetsIgnoringVisibility 在全屏窗口仍返回真实状态栏高度，而在不重叠状态栏的分屏下屏/小窗仍为 0。
            val ignoringVisibilityStatusTop = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars()).top
            val cutoutTop = insets.displayCutout?.safeInsetTop ?: 0
            @Suppress("DEPRECATION")
            val legacyTop = insets.systemWindowInsetTop
            return selectStatusBarInset(
                hasInsets = true,
                statusBarTop = statusTop,
                displayCutoutTop = cutoutTop,
                legacySystemWindowInsetTop = legacyTop,
                resourceStatusBarHeight = 0,
                density = root.resources.displayMetrics.density,
                ignoringVisibilityStatusBarTop = ignoringVisibilityStatusTop
            )
        }
        val resources = root.resources
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        val resourceHeight = if (id != 0) resources.getDimensionPixelSize(id) else 0
        return selectStatusBarInset(
            hasInsets = false,
            statusBarTop = 0,
            displayCutoutTop = 0,
            legacySystemWindowInsetTop = 0,
            resourceStatusBarHeight = resourceHeight,
            density = resources.displayMetrics.density
        )
    }

    internal fun selectStatusBarInset(
        hasInsets: Boolean,
        statusBarTop: Int,
        displayCutoutTop: Int,
        legacySystemWindowInsetTop: Int = 0,
        resourceStatusBarHeight: Int = 0,
        density: Float = 1f,
        isAtLeastApi30: Boolean = AndroidVersion.isAtLeast(AndroidVersion.R),
        ignoringVisibilityStatusBarTop: Int = 0
    ): Int {
        if (hasInsets) {
            return if (isAtLeastApi30) {
                maxOf(statusBarTop, ignoringVisibilityStatusBarTop, displayCutoutTop).coerceAtLeast(0)
            } else {
                maxOf(statusBarTop, ignoringVisibilityStatusBarTop, displayCutoutTop, legacySystemWindowInsetTop).coerceAtLeast(0)
            }
        }
        if (resourceStatusBarHeight > 0) return resourceStatusBarHeight
        return (24f * density).roundToInt()
    }

    internal fun isVerticalRecyclerView(view: View): Boolean = HostRecyclerAccess.isVerticalRecyclerView(view)

    internal fun recyclerScrollState(view: View): Int = HostRecyclerAccess.scrollStateOf(view)

    /**
     * 将纵向列表锚定回首项起点（decoratedTop == paddingTop），委托共享的 [HostRecyclerAccess.anchorToTop]。
     */
    internal fun anchorRecyclerToTop(view: View) = HostRecyclerAccess.anchorToTop(view)

    /**
     * 顶栏之下的滚动内边距与下拉刷新参数。
     *
     * @param topPadding 列表要用的顶部内边距（胶囊行高度）；搜索区由 pager 位移占位。
     * @param spinnerTravelBase 下拉刷新提示球的**行程基准**：`SwipeRefreshLayout` 的 `end` 同时
     *   决定"球的行程"和"停下后够到哪"，它是**距离**不是位置；内容上延后不能跟着一起挪，
     *   跟着挪会让提示球按同比例变快（实测 1.9 倍，手感就是"轻轻一拉球就飞下去"）。
     *   这里传未经上延的基础内边距，只有静止位置（`start`）跟着上延走。
     */
    internal fun applyScrollPadding(
        view: View,
        topPadding: Int,
        density: Float,
        spinnerTravelBase: Int = topPadding
    ) {
        // 宿主 RecyclerView 属于另一份 ClassLoader，连同其子类统一经缓存类型识别。
        if (HostRecyclerAccess.isRecyclerView(view)) {
            // 胶囊只占用纵向内容流的顶部；直播分区、轮播和横向海报不能被推到自身高度之外。
            // 仅当该横向 RecyclerView 是 ViewPager2 的内部页容器时继续递归进各分页。
            if (!isVerticalRecyclerView(view)) {
                val isPager2Strip = (view.parent as? View)?.let(HostRecyclerAccess::isViewPager2Like) == true
                if (isPager2Strip && view is ViewGroup) {
                    for (i in 0 until view.childCount) {
                        applyScrollPadding(view.getChildAt(i), topPadding, density, spinnerTravelBase)
                    }
                }
                return
            }
            if (view.paddingTop != topPadding) {
                val wasAtTop = !view.canScrollVertically(-1)
                view.setPadding(view.paddingLeft, topPadding, view.paddingRight, view.paddingBottom)
                // setPadding 会保留已布局卡片的旧坐标。冷启动首项或 9.21+ WindowPaneStyleComponent 覆写后，
                // 首项可能停在 5dp 处被胶囊遮挡并误判为已滚动。仅原本在顶部时精确重建首项锚点。
                if (wasAtTop) {
                    anchorRecyclerToTop(view)
                }
            }
            (view as? ViewGroup)?.let { if (it.clipToPadding) it.clipToPadding = false }
            return
        }
        if (HostRecyclerAccess.isSwipeRefresh(view)) {
            alignSwipeRefresh(view, topPadding, density, spinnerTravelBase)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyScrollPadding(view.getChildAt(i), topPadding, density, spinnerTravelBase)
            }
        }
    }

    /**
     * 基于宿主当前真实起止偏移与弱引用基准账本，将下拉刷新起止点整体下移 [topPadding]：
     * - 兼容标准 40dp 与装扮 56dp（以及任意宿主自定义起止点），保持原生 1.0x 拉动行程；
     * - 经 [HostSwipeRefreshOffsetTracker] 识别装扮重载仅覆写 `mOriginalOffsetTop` 的半覆写态，避免二次下移；
     * - 刷新进行中由 [HostRecyclerAccess.setProgressViewOffsetIfIdle] 延后处理，不打断原生转圈动画。
     */
    internal fun alignSwipeRefresh(
        view: View,
        topPadding: Int,
        density: Float,
        spinnerTravelBase: Int = topPadding,
        nowMs: Long = 0L
    ): Boolean {
        val current = HostRecyclerAccess.readProgressViewOffsetsPacked(view)
        if (current != HostRecyclerAccess.NO_PROGRESS_OFFSETS) {
            val curStart = HostRecyclerAccess.unpackProgressStart(current)
            val curEnd = HostRecyclerAccess.unpackProgressEnd(current)
            val planned = refreshOffsetTracker.planShiftPacked(view, curStart, curEnd, topPadding, nowMs)
            if (planned == HostSwipeRefreshOffsetTracker.ALIGN_ALREADY ||
                planned == HostSwipeRefreshOffsetTracker.ALIGN_SUPPRESSED
            ) {
                return true
            }
            val targetStart = HostRecyclerAccess.unpackProgressStart(planned)
            val targetEnd = HostRecyclerAccess.unpackProgressEnd(planned)
            val applied = HostRecyclerAccess.setProgressViewOffsetIfIdle(
                view = view,
                scale = false,
                start = targetStart,
                end = targetEnd
            )
            if (applied) {
                refreshOffsetTracker.recordApplied(view, curStart, curEnd, targetStart, targetEnd, nowMs)
            }
            return applied
        }
        return HostRecyclerAccess.setProgressViewOffsetIfIdle(
            view = view,
            scale = false,
            start = topPadding,
            end = spinnerTravelBase + (40f * density).roundToInt()
        )
    }

    /**
     * 切页后重建的列表要重新吃一遍顶栏内边距。[scrollPadding] / [spinnerTravelBase] 由
     * [HostTopFusionBinding] 持有。切页只恢复固定胶囊行内边距，搜索区占位与原生刷新行程分开。
     */
    private fun setupViewPagerPageChangeListener(
        viewPager: ViewGroup,
        scrollPadding: () -> Int,
        spinnerTravelBase: () -> Int
    ): AutoCloseable? = runCatching {
        if (HostRecyclerAccess.isViewPager2(viewPager)) {
            val strip = (if (viewPager.childCount > 0) viewPager.getChildAt(0) else null) as? ViewGroup
                ?: return@runCatching null
            val pagerRef = WeakReference(viewPager)
            val stripRef = WeakReference(strip)
            var lastItem = HostRecyclerAccess.currentItemOf(viewPager)
            var lastChildren = strip.childCount
            var posted = false
            val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                HostThreadGuard.run("host.top.page_layout") {
                    val targetPager = pagerRef.get() ?: return@run
                    val targetStrip = stripRef.get() ?: return@run
                    val currentItem = HostRecyclerAccess.currentItemOf(targetPager)
                    val childCount = targetStrip.childCount
                    if (currentItem == lastItem && childCount == lastChildren) return@run
                    lastItem = currentItem
                    lastChildren = childCount
                    if (posted) return@run
                    posted = true
                    targetPager.post(HostThreadGuard.runnable("host.top.page_padding") {
                        posted = false
                        applyScrollPadding(
                            targetPager,
                            scrollPadding(),
                            targetPager.resources.displayMetrics.density,
                            spinnerTravelBase()
                        )
                    })
                }
            }
            strip.addOnLayoutChangeListener(layoutListener)
            return@runCatching AutoCloseable {
                stripRef.get()?.removeOnLayoutChangeListener(layoutListener)
            }
        }
        val listenerClass = KavaMemberLookup.classOrNull(viewPager.javaClass.classLoader, "androidx.viewpager.widget.ViewPager\$OnPageChangeListener")
            ?: return@runCatching null
        val addListenerMethod = KavaMemberLookup.inheritedMethodOrNull(viewPager.javaClass, "addOnPageChangeListener", listenerClass)
            ?: return@runCatching null
        val removeListenerMethod = KavaMemberLookup.inheritedMethodOrNull(viewPager.javaClass, "removeOnPageChangeListener", listenerClass)
        val pagerRef = WeakReference(viewPager)
        val handler = createPageChangeProxyHandler {
            val targetPager = pagerRef.get() ?: return@createPageChangeProxyHandler
            targetPager.post(HostThreadGuard.runnable("host.top.page_padding") {
                applyScrollPadding(
                    targetPager,
                    scrollPadding(),
                    targetPager.resources.displayMetrics.density,
                    spinnerTravelBase()
                )
            })
        }
        val proxy = java.lang.reflect.Proxy.newProxyInstance(
            viewPager.javaClass.classLoader,
            arrayOf(listenerClass),
            handler
        )
        addListenerMethod.invoke(viewPager, proxy)
        AutoCloseable {
            pagerRef.get()?.let { targetPager ->
                runCatching { removeListenerMethod?.invoke(targetPager, proxy) }
            }
        }
    }.getOrNull()

    internal fun createPageChangeProxyHandler(onSelected: () -> Unit): java.lang.reflect.InvocationHandler =
        java.lang.reflect.InvocationHandler { proxy, method, args ->
            when (method.name) {
                "onPageSelected" -> {
                    HostThreadGuard.run("host.top.page_selected") { onSelected() }
                    null
                }
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "HostTopBarPageChangeListener"
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 0f
                    Double::class.javaPrimitiveType -> 0.0
                    Byte::class.javaPrimitiveType -> 0.toByte()
                    Short::class.javaPrimitiveType -> 0.toShort()
                    Char::class.javaPrimitiveType -> '\u0000'
                    else -> null
                }
            }
        }

    internal fun findViewPager(root: ViewGroup): ViewGroup? {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (HostRecyclerAccess.isViewPagerLike(child)) {
                return child as? ViewGroup
            }
            if (child is ViewGroup) {
                val found = findViewPager(child)
                if (found != null) return found
            }
        }
        return null
    }


    /** 定位顶栏各核心构件 */
    internal fun locateTopBarHierarchy(
        root: ViewGroup,
        fragment: Any?,
        searchFieldName: String?
    ): TopBarHierarchy? {
        var searchRow: View? = null
        if (fragment != null && !searchFieldName.isNullOrBlank()) {
            val field = KavaMemberLookup.fieldOrNull(fragment.javaClass, searchFieldName, includeSuperclasses = true)
            val searchTextView = runCatching { field?.get(fragment) as? View }.getOrNull()
            if (searchTextView != null) {
                searchRow = findTopLevelRowInRoot(root, searchTextView)
            }
        }

        // 策略 1：通过已知 Tab 文本（"推荐"、"热门"、"直播"、"动画" 等）向上推导
        val tabView = findViewByText(root, setOf("推荐", "热门", "直播", "动画", "影视", "追番", "Recommend", "Hot"))
        if (tabView != null) {
            val tabItem = tabView.parent as? ViewGroup
            val tabStrip = tabItem?.parent as? ViewGroup
            val tabContainer = (tabStrip?.parent as? ViewGroup) ?: tabStrip

            if (tabContainer != null) {
                val candidateDock = findRowContainer(root, tabContainer) ?: tabContainer
                val searchIcon = findSearchIcon(candidateDock)
                ModernHookLog.info("[BIL] locateTopBarHierarchy: candidateDock=${candidateDock.javaClass.name}, res=${resourceName(candidateDock, candidateDock.id)}, parent=${candidateDock.parent?.javaClass?.name}, tabContainer=${tabContainer.javaClass.name}")
                return TopBarHierarchy(
                    topBarDock = candidateDock,
                    searchRow = searchRow,
                    tabContainer = tabContainer,
                    searchIconView = searchIcon
                )
            }
        }

        // 策略 2：通过资源 ID 推导
        val context = root.context
        val candidateIds = listOf("tabs_layout", "channel_layout", "top_bar", "channel_tab_layout", "sliding_tabs", "tab_layout", "home_top_bar")
        for (idName in candidateIds) {
            val resId = context.resources.getIdentifier(idName, "id", context.packageName)
            if (resId != 0) {
                val view = root.findViewById<View>(resId)
                if (view is ViewGroup) {
                    val candidateDock = findRowContainer(root, view) ?: view
                    val searchIcon = findSearchIcon(candidateDock)
                    return TopBarHierarchy(
                        topBarDock = candidateDock,
                        searchRow = searchRow,
                        tabContainer = view,
                        searchIconView = searchIcon
                    )
                }
            }
        }

        return null
    }

    private fun findTopLevelRowInRoot(root: ViewGroup, target: View): View? {
        var current: View = target
        while (current.parent is View) {
            val p = current.parent as View
            if (p === root || p.parent === root) {
                return current
            }
            current = p
        }
        return null
    }

    private fun findRowContainer(root: ViewGroup, tabContainer: ViewGroup): ViewGroup? {
        var current: ViewGroup = tabContainer
        while (current.parent is ViewGroup) {
            val p = current.parent as ViewGroup
            if (p === root) return current
            val pName = p.javaClass.simpleName.lowercase()
            val pRes = resourceName(p, p.id).lowercase()
            if (pName.contains("appbar") || pName.contains("coordinator")) {
                return current
            }
            // 严禁将包含 ViewPager 的多页主容器（如 primary_multi_page_layout）误判为顶栏单行！
            if (pRes.contains("multi_page") || pRes.contains("pager_layout") || hasViewPagerChild(p)) {
                return current
            }
            val currentRes = resourceName(current, current.id).lowercase()
            if (currentRes.contains("tabs_layout") || currentRes.contains("tab_layout") || currentRes.contains("top_bar")) {
                return current
            }
            if (p.childCount > 1) {
                return p
            }
            current = p
        }
        return current
    }

    private fun hasViewPagerChild(vg: ViewGroup): Boolean {
        for (i in 0 until vg.childCount) {
            if (vg.getChildAt(i).javaClass.simpleName.contains("ViewPager")) {
                return true
            }
        }
        return false
    }

    private fun findSearchIcon(dock: ViewGroup): View? {
        for (i in 0 until dock.childCount) {
            val child = dock.getChildAt(i)
            val name = resourceName(child, child.id).lowercase()
            if (name.contains("search") && !name.contains("text")) {
                return child
            }
            if (child is ViewGroup) {
                val found = findSearchIcon(child)
                if (found != null) return found
            }
        }
        return null
    }

    private fun findViewByText(root: ViewGroup, targets: Set<String>): View? {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child is TextView && child.text?.toString() in targets) {
                return child
            }
            if (child is ViewGroup) {
                val found = findViewByText(child, targets)
                if (found != null) return found
            }
        }
        return null
    }

    private fun resourceName(view: View, id: Int): String =
        HostViewResourceNames.name(view, id)
}

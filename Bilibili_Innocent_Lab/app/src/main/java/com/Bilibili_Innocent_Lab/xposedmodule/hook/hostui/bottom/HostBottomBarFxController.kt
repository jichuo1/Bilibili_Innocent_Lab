// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.bottom

import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostChromeTheme
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostChromeArtwork
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostChromeColors
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostDockClearance
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostDockClearanceReader
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostGlowView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostSurfaceScope
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostSurfaceStyle
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostTouchGlowBinding
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostViewResourceNames

import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.HostChromeAttachments
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.HostChromeValueLedger
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookLog
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import android.graphics.Outline
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import io.github.jichuo1.meguviz.android.extensions.parentOrNull
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** 宿主底栏装配与原生图标适配；材质交给 HostSurfaceScope，交互交给 DockLayer。 */
internal object HostBottomBarFxController {

    private val attachments = HostChromeAttachments()
    private val attachedHosts = Collections.newSetFromMap(WeakHashMap<ViewGroup, Boolean>())

    fun attach(tabHost: ViewGroup, config: HostBottomBarFxConfig,
        onApplied: () -> Unit = {}, onMissing: () -> Unit = {},
        onError: (Throwable) -> Unit = { ModernHookLog.error("[BIL] 底栏装配失败", it) }) {
        if (!config.liquidGlass && !config.touchGlow) return
        attachments.post(tabHost, { attachInternal(tabHost, config) }, onApplied, onMissing, onError)
    }

    private fun attachInternal(tabHost: ViewGroup, config: HostBottomBarFxConfig): Boolean {
        if (tabHost in attachedHosts) return true
        if (!tabHost.isAttachedToWindow || tabHost.width <= 0 || tabHost.height <= 0) return false

        val context = tabHost.context
        val density = tabHost.resources.displayMetrics.density
        val theme = HostChromeTheme(context)
        val colors = theme.read()
        val isDark = colors.dark
        val palette = colors.palette()

        // 1. 查找底栏内原有构件
        val bgId = context.resources.getIdentifier("tab_background", "id", context.packageName)
        val divId = context.resources.getIdentifier("bottom_tab_divider", "id", context.packageName)
        val containerId = context.resources.getIdentifier("container", "id", context.packageName)

        val container = (if (containerId != 0) tabHost.findViewById<ViewGroup>(containerId) else null)
            ?: (0 until tabHost.childCount).map { tabHost.getChildAt(it) }
                .filterIsInstance<ViewGroup>().firstOrNull()

        // 小底栏和无字模式仅调整模块胶囊，不能把胶囊几何套到官方底栏。
        if (!config.liquidGlass) {
            if (config.touchGlow) HostTouchGlowBinding.attach(tabHost)
            attachedHosts.add(tabHost)
            return true
        }

        if (container == null || container.childCount == 0) return false
        val fit = dockFit(tabHost, container, config, density)
        val inset = HostNavigationMotion.INSET_DP * density

        // 2. 悬浮胶囊几何形态与 Liquid Glass 外壳背景
        val backdrop = if (config.liquidGlass) HostSurfaceScope(tabHost, colors, appearance = config.appearance) else null
        if (config.liquidGlass) {
            val lp = tabHost.layoutParams
            if (lp != null) {
                if (lp is FrameLayout.LayoutParams) {
                    lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                } else if (hasSuperclassNamed(lp, "androidx.coordinatorlayout.widget.CoordinatorLayout\$LayoutParams")) {
                    runCatching {
                        KavaMemberLookup.fieldOrNull(lp.javaClass, "gravity", includeSuperclasses = true)
                            ?.setInt(lp, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                    }
                }
                tabHost.layoutParams = lp
            }
            applyDockFit(tabHost, fit, density)
        }
        if (config.liquidGlass) {
            prepareGlassContainer(tabHost)

            // 应用模块浮动底栏原版 Liquid Glass 材质：常量色罩 + 实时透镜采样（模糊/折射底下的内容）
            backdrop?.floating(tabHost, isDark, fit.heightDp / 2f)
        }

        val insetH = inset.roundToInt()

        // 3. 清除宿主分割线/背景、对齐内容：宿主会在按压、切页、重建 tab 时把官方背景重新挂回来，
        //    所以保留整树清理，但改成"按需触发 + 合并到一帧一次"。逐帧路径只剩 pre-draw 里的
        //    O(items) 空判与对齐（见 HostBottomBarDockLayer.preDrawListener），不再每帧全树递归。
        var sanitizePosted = false
        val sanitizeRunnable = Runnable { HostThreadGuard.run("host.bottom.sanitize") {
            sanitizePosted = false
            if (!tabHost.isAttachedToWindow) return@Runnable
            val currentDensity = tabHost.resources.displayMetrics.density
            val currentInsetH = (HostNavigationMotion.INSET_DP * currentDensity).roundToInt()
            val chromeColors = theme.read()
            if (config.liquidGlass) {
                // 角标强调色跟随当前换肤值：日夜或装扮切换后下一次清理即重新着色。
                val badge = if (config.badgeAccent) HostDockBadgePolicy.style(chromeColors.accent) else null
                stripAllHostArtifacts(tabHost, isRoot = true, badge = badge)
            }
            alignTabContent(tabHost, container, currentDensity, currentInsetH, config, chromeColors)
            // 冷启动时底栏还没有尺寸、找不到采样源；布局稳定后每次清理都顺手补一次定位（命中即 O(1)）。
            backdrop?.revalidate()
        } }
        val requestSanitization = {
            if (!sanitizePosted && tabHost.isAttachedToWindow) {
                sanitizePosted = true
                tabHost.postOnAnimation(sanitizeRunnable)
            }
        }
        requestSanitization()

        tabHost.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = HostThreadGuard.run("host.bottom.attach") {
                requestSanitization()
            }
            override fun onViewDetachedFromWindow(v: View) = HostThreadGuard.run("host.bottom.detach") {
                sanitizePosted = false
                tabHost.removeCallbacks(sanitizeRunnable)
            }
        })
        tabHost.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            HostThreadGuard.run("host.bottom.layout") { requestSanitization() }
        }


        // 4. 插入专属硬件加速指示滑块、柔光图层与实时透镜 (放在最底层)
        val dockLayer = HostBottomBarDockLayer(
            context, config, tabHost, container, palette, isDark, backdrop, requestSanitization,
            theme = theme
        )
        tabHost.addView(
            dockLayer,
            0,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        // 5. 挂接统一全域触控手势
        tabHost.setOnTouchListener { _, event ->
            dockLayer.dispatchTouch(event, -1)
        }
        dockLayer.setOnTouchListener { _, event ->
            dockLayer.dispatchTouch(event, -1)
        }

        container.let { c ->
            c.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                HostThreadGuard.run("host.bottom.container.layout") { requestSanitization() }
            }

            fun hookTabTouch() {
                requestSanitization()
                for (i in 0 until c.childCount) {
                    val tabItem = c.getChildAt(i)
                    tabItem.background = null
                    tabItem.foreground = null
                    (tabItem as? FrameLayout)?.foreground = null
                    tabItem.setOnTouchListener { _, event ->
                        dockLayer.dispatchTouch(event, i)
                    }
                }
            }
            hookTabTouch()
            c.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View?, child: View?) = HostThreadGuard.run("host.bottom.hierarchy") {
                    // 宿主重建 tab 时内容层可能整体被替换：重找实时透镜的采样源。
                    backdrop?.revalidate()
                    hookTabTouch()
                }

                override fun onChildViewRemoved(parent: View?, child: View?) = HostThreadGuard.run("host.bottom.hierarchy") {
                    backdrop?.revalidate()
                    hookTabTouch()
                }
            })
        }
        attachedHosts.add(tabHost)
        return true
    }

    /** 材质接管时建立完整合成层；之后的宿主显示/隐藏动画仍由宿主管理。 */
    internal fun prepareGlassContainer(tabHost: View) {
        // 真机宿主容器可遗留 alpha=0.98。整层透明会重新混入清晰原图，
        // 即使模糊输入和 backdropOpacity 都为 1；透明感应由玻璃材质自身合成。
        tabHost.alpha = 1f
        tabHost.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (view.width > 0 && view.height > 0) {
                    outline.setRoundRect(0, 0, view.width, view.height, view.height / 2f)
                }
            }
        }
        tabHost.clipToOutline = true
        // 外侧软阴影由父级 overlay 绘制；平台 elevation 会从半透明玻璃内部透出灰边。
        tabHost.elevation = 0f
    }

    private data class IconSize(var width: Int, var height: Int, var appliedWidth: Int = -1, var appliedHeight: Int = -1)
    private val iconSizes = WeakHashMap<View, IconSize>()

    private fun fitGarbIcons(group: ViewGroup, density: Float, config: HostBottomBarFxConfig, personalized: Boolean,
                             barHeightDp: Float) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            val name = resourceName(child, child.id)
            if (name == "tab_svg" || name == "tab_icon") {
                val lp = child.layoutParams ?: continue
                if (!personalized) {
                    val old = iconSizes.remove(child) ?: continue
                    if (lp.width == old.appliedWidth && lp.height == old.appliedHeight) {
                        lp.width = old.width; lp.height = old.height; child.layoutParams = lp
                    }
                    continue
                }
                if (lp.width <= 0 || lp.height <= 0) continue
                val size = iconSizes.getOrPut(child) { IconSize(lp.width, lp.height) }
                if (lp.width != size.appliedWidth || lp.height != size.appliedHeight) {
                    size.width = lp.width; size.height = lp.height
                }
                val maxHeight = minOf(if (config.iconOnly) 36f else 32f,
                    barHeightDp - if (config.iconOnly) 12f else 26f) * density
                val scale = minOf(1f, maxHeight / size.height, 48f * density / size.width)
                val width = (size.width * scale).roundToInt().coerceAtLeast(1)
                val height = (size.height * scale).roundToInt().coerceAtLeast(1)
                size.appliedWidth = width; size.appliedHeight = height
                if (lp.width != width || lp.height != height) {
                    lp.width = width; lp.height = height; child.layoutParams = lp
                }
            } else if (child is ViewGroup) fitGarbIcons(child, density, config, personalized, barHeightDp)
        }
    }

    private fun resourceName(view: View, id: Int): String =
        view.resources?.let { HostViewResourceNames.name(it, id) }.orEmpty()

    /**
     * 垂直居中对齐底栏内容 (图标或图文组合居中于当前高度的底栏内)。
     * 消除文字过度靠下或图标独占居中的视觉失衡，完全还原模块导航栏的人机工程布局。
     */
    fun alignTabContent(
        tabHost: ViewGroup,
        container: ViewGroup?,
        density: Float,
        insetH: Int,
        config: HostBottomBarFxConfig = HostBottomBarFxConfig(),
        colors: HostChromeColors? = null
    ) {
        if (container == null || !config.liquidGlass) return
        // 逐帧只比较：导航模式、窗口尺寸或宿主白条变化时才写回布局参数。
        val fit = dockFit(tabHost, container, config, density)
        applyDockFit(tabHost, fit, density)
        val barHeight = tabHost.height.takeIf { it > 0 } ?: (fit.heightDp * density).roundToInt()

        // 1. 宿主中间层包装容器 (例如包裹 divider 与 container 的 LinearLayout) 铺满并居中
        val contentParent = container.parent as? ViewGroup
        if (contentParent != null && contentParent != tabHost) {
            val clp = contentParent.layoutParams
            if (clp != null) {
                var changed = false
                if (clp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                    clp.height = ViewGroup.LayoutParams.MATCH_PARENT
                    changed = true
                }
                if (clp is FrameLayout.LayoutParams && clp.gravity != Gravity.CENTER) {
                    clp.gravity = Gravity.CENTER
                    clp.topMargin = 0
                    clp.bottomMargin = 0
                    changed = true
                }
                if (changed) contentParent.layoutParams = clp
            }
            contentParent.setPadding(0, 0, 0, 0)
            if (tabHost.width > 0 && barHeight > 0) {
                if (contentParent.top != 0 || contentParent.bottom != barHeight) {
                    contentParent.layout(0, 0, tabHost.width, barHeight)
                }
            }
        }

        // 2. container 左右内嵌 insetH，上下内边距清零，高度 MATCH_PARENT
        val lp = container.layoutParams
        if (lp != null) {
            var changed = false
            if (lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT
                changed = true
            }
            if (lp is ViewGroup.MarginLayoutParams && (lp.topMargin != 0 || lp.bottomMargin != 0)) {
                lp.topMargin = 0
                lp.bottomMargin = 0
                changed = true
            }
            if (changed) container.layoutParams = lp
        }
        container.setPaddingRelative(insetH, 0, insetH, 0)
        container.clipToPadding = false
        if (tabHost.width > 0 && barHeight > 0) {
            if (container.top != 0 || container.bottom != barHeight) {
                container.layout(0, 0, tabHost.width, barHeight)
            }
        }

        // 3. 遍历每一个 Tab 项，确保 tab 高度铺满，且内部 normal_ll (包含图标与文字) 整体垂直居中
        for (i in 0 until container.childCount) {
            val tab = container.getChildAt(i) as? ViewGroup ?: continue
            if (tab.visibility == View.GONE) continue
            if (config.liquidGlass) {
                if (tab.background != null) tab.background = null
                if (tab.foreground != null) tab.foreground = null
                if (tab is FrameLayout && tab.foreground != null) tab.foreground = null
                if (tab.isPressed) tab.isPressed = false
            }
            tab.setPadding(0, 0, 0, 0)

            val tlp = tab.layoutParams
            if (tlp != null && tlp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                tlp.height = ViewGroup.LayoutParams.MATCH_PARENT
                tab.layoutParams = tlp
            }
            if (barHeight > 0 && (tab.top != 0 || tab.bottom != barHeight)) {
                tab.layout(tab.left, 0, tab.right, barHeight)
            }

            // 对齐 tab 内部承载图标和文字的布局
            for (j in 0 until tab.childCount) {
                val child = tab.getChildAt(j)
                val cId = child.id
                val name = resourceName(child, cId)

                if (name.contains("normal") || hasSuperclassNamed(child, "androidx.constraintlayout.widget.ConstraintLayout")) {
                    if (child is ViewGroup) fitGarbIcons(child, density, config, colors?.garbAccent != null, fit.heightDp)
                    if (!config.iconOnly && child is ViewGroup && (fit.contentScale < 1f || labelsScaled)) scaleTabLabels(child, fit.contentScale)
                    if (config.iconOnly && child is ViewGroup) {
                        hideTabLabels(child)
                        child.setPadding(0, 0, 0, 0)
                        if (child is LinearLayout) child.gravity = Gravity.CENTER
                    }
                    // normal_ll 必须是 WRAP_CONTENT，由内容自然决定高度
                    val clp = child.layoutParams
                    if (clp is FrameLayout.LayoutParams) {
                        var nlpChanged = false
                        if (clp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
                            clp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                            nlpChanged = true
                        }
                        if (clp.gravity != Gravity.CENTER) {
                            clp.gravity = Gravity.CENTER
                            nlpChanged = true
                        }
                        if (clp.topMargin != 0 || clp.bottomMargin != 0) {
                            clp.topMargin = 0
                            clp.bottomMargin = 0
                            nlpChanged = true
                        }
                        if (nlpChanged) child.layoutParams = clp
                    }
                    // 切页绑定会重新显示文字。pre-draw 中隐藏它以后，旧 measuredHeight
                    // 仍包含文字；必须当帧重测，否则图标先按图文高度上移，下一帧才居中。
                    val remeasured = (config.iconOnly || colors?.garbAccent != null) && child.isLayoutRequested && barHeight > 0
                    if (remeasured) {
                        val margins = clp as? ViewGroup.MarginLayoutParams
                        val parentWidth = tab.width.takeIf { it > 0 } ?: tab.measuredWidth
                        child.measure(
                            ViewGroup.getChildMeasureSpec(
                                View.MeasureSpec.makeMeasureSpec(parentWidth, View.MeasureSpec.EXACTLY),
                                tab.paddingLeft + tab.paddingRight + (margins?.leftMargin ?: 0) + (margins?.rightMargin ?: 0),
                                clp?.width ?: ViewGroup.LayoutParams.WRAP_CONTENT
                            ),
                            ViewGroup.getChildMeasureSpec(
                                View.MeasureSpec.makeMeasureSpec(barHeight, View.MeasureSpec.EXACTLY),
                                tab.paddingTop + tab.paddingBottom + (margins?.topMargin ?: 0) + (margins?.bottomMargin ?: 0),
                                clp?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT
                            )
                        )
                    }
                    val ch = child.measuredHeight.takeIf { it > 0 } ?: child.height
                    if (barHeight > 0 && ch > 0) {
                        val targetTop = ((barHeight - ch) / 2f).roundToInt()
                        if (remeasured || child.top != targetTop || child.bottom != targetTop + ch) {
                            child.layout(child.left, targetTop, child.right, targetTop + ch)
                        }
                    }

                    // 优化文字属性，去除字体上下溢出内边距并完全居中
                    if (child is ViewGroup) {
                        for (k in 0 until child.childCount) {
                            val subChild = child.getChildAt(k)
                            if (subChild is TextView) {
                                subChild.includeFontPadding = false
                                subChild.gravity = Gravity.CENTER
                                if (colors?.garbAccent != null) {
                                    val palette = colors.palette()
                                    val foreground = if (tab.isSelected) palette.primary else palette.textPrimary
                                    if (subChild.currentTextColor != foreground) subChild.setTextColor(foreground)
                                }
                            }
                        }
                    }
                } else if (name.contains("publish") || child.javaClass.simpleName.contains("Publish")) {
                    val plp = child.layoutParams as? FrameLayout.LayoutParams
                    if (plp != null && plp.gravity != Gravity.CENTER) {
                        plp.gravity = Gravity.CENTER
                        child.layoutParams = plp
                    }
                    val ch = child.measuredHeight.takeIf { it > 0 } ?: child.height
                    if (barHeight > 0 && ch > 0) {
                        val targetTop = ((barHeight - ch) / 2f).roundToInt()
                        if (child.top != targetTop || child.bottom != targetTop + ch) {
                            child.layout(child.left, targetTop, child.right, targetTop + ch)
                        }
                    }
                }
            }
        }
    }

    private class DockFitMemo(
        val signature: Long,
        val tabCount: Int,
        val density: Float,
        val fontScale: Float,
        val isRtl: Boolean,
        val compact: Boolean,
        val iconOnly: Boolean,
        val liquidGlass: Boolean,
        val fit: HostDockFit
    )
    private val dockFits = WeakHashMap<ViewGroup, DockFitMemo>()

    /**
     * 底栏贴在父布局底部（gravity BOTTOM），父布局下沿即量白条与导航栏的基准。
     * 逐帧入口：窗口 insets、密度、字体缩放与容器方向都没变时直接复用，不读取也不分配。
     */
    private fun dockFit(
        tabHost: ViewGroup,
        container: ViewGroup?,
        config: HostBottomBarFxConfig,
        density: Float
    ): HostDockFit {
        val parent = tabHost.parentOrNull()
        var tabCount = 5
        if (container != null) {
            tabCount = 0
            for (i in 0 until container.childCount) if (container.getChildAt(i).visibility != View.GONE) tabCount++
        }
        val liveDensity = tabHost.resources?.displayMetrics?.density?.takeIf { it > 0f } ?: density
        val fontScale = tabHost.resources?.configuration?.fontScale ?: 1f
        val isRtl = tabHost.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val signature = parent?.let(HostDockClearanceReader::signature) ?: 0L
        dockFits[tabHost]?.let {
            if (it.signature == signature && it.tabCount == tabCount &&
                it.density == liveDensity && it.fontScale == fontScale && it.isRtl == isRtl &&
                it.compact == config.compact && it.iconOnly == config.iconOnly &&
                it.liquidGlass == config.liquidGlass
            ) return it.fit
        }
        val parentWidth = parent?.width?.takeIf { it > 0 } ?: tabHost.resources.displayMetrics.widthPixels
        val hPadding = if (parent != null) {
            if (parent.isPaddingRelative) parent.paddingStart + parent.paddingEnd
            else parent.paddingLeft + parent.paddingRight
        } else 0
        val availableWidth = (parentWidth - hPadding).coerceAtLeast(0)
        val clearance = parent?.let { HostDockClearanceReader.read(it, HostDockFitPolicy::bottomDp) } ?: HostDockClearance()
        return HostDockFitPolicy.fit(config, availableWidth / liveDensity, tabCount, clearance, fontScale, isRtl).also {
            dockFits[tabHost] = DockFitMemo(
                signature, tabCount, liveDensity, fontScale, isRtl,
                config.compact, config.iconOnly, config.liquidGlass, it
            )
        }
    }

    private fun applyDockFit(tabHost: ViewGroup, fit: HostDockFit, density: Float) {
        val lp = tabHost.layoutParams ?: return
        val liveDensity = tabHost.resources?.displayMetrics?.density?.takeIf { it > 0f } ?: density
        val height = (fit.heightDp * liveDensity).roundToInt()
        val marginStart = (fit.marginStartDp * liveDensity).roundToInt()
        val marginEnd = (fit.marginEndDp * liveDensity).roundToInt()
        val isRtl = tabHost.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val marginLeft = if (isRtl) marginEnd else marginStart
        val marginRight = if (isRtl) marginStart else marginEnd
        val bottom = (fit.bottomDp * liveDensity).roundToInt()
        val margins = lp as? ViewGroup.MarginLayoutParams
        if (lp.height == height && (margins == null ||
                (margins.leftMargin == marginLeft && margins.rightMargin == marginRight &&
                    margins.marginStart == marginStart && margins.marginEnd == marginEnd &&
                    margins.bottomMargin == bottom))) return
        // 没有外边距的布局参数仍按原逻辑定高度，只是无法悬浮。
        lp.height = height
        if (margins != null) {
            margins.leftMargin = marginLeft
            margins.rightMargin = marginRight
            margins.marginStart = marginStart
            margins.marginEnd = marginEnd
            margins.bottomMargin = bottom
        }
        tabHost.layoutParams = lp
    }

    private val labelSizes = HostChromeValueLedger<TextView, Float>({ it.textSize },
        { view, value -> view.setTextSize(TypedValue.COMPLEX_UNIT_PX, value) })
    private var labelsScaled = false

    /** 窄屏随槽位等比缩小文字；宿主重设字号时账本以新字号为基准，恢复后不再遍历。 */
    private fun scaleTabLabels(group: ViewGroup, scale: Float) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is TextView) {
                if (scale < 1f) {
                    labelsScaled = true
                    labelSizes.apply(child) { it * scale }
                } else labelSizes.restore(child)
            } else if (child is ViewGroup) scaleTabLabels(child, scale)
        }
    }

    /** Only hide labels inside normal tab content; badge and publish overlays remain intact. */
    private fun hideTabLabels(group: ViewGroup) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            val name = resourceName(child, child.id)
            if (name.contains("badge") || name.contains("red") || name.contains("notify")) continue
            if (child is TextView) {
                if (child.visibility != View.GONE) child.visibility = View.GONE
            } else if (child is ViewGroup) {
                hideTabLabels(child)
            }
            if (child !is TextView) {
                val lp = child.layoutParams
                if (lp is ViewGroup.MarginLayoutParams && (lp.topMargin != 0 || lp.bottomMargin != 0)) {
                    lp.topMargin = 0
                    lp.bottomMargin = 0
                    child.layoutParams = lp
                }
                if (hasSuperclassNamed(lp, "androidx.constraintlayout.widget.ConstraintLayout\$LayoutParams")) {
                    runCatching {
                        val lpClass = lp.javaClass
                        val topToTop = KavaMemberLookup.fieldOrNull(lpClass, "topToTop", includeSuperclasses = true)
                        val bottomToBottom = KavaMemberLookup.fieldOrNull(lpClass, "bottomToBottom", includeSuperclasses = true)
                        val topToBottom = KavaMemberLookup.fieldOrNull(lpClass, "topToBottom", includeSuperclasses = true)
                        val bottomToTop = KavaMemberLookup.fieldOrNull(lpClass, "bottomToTop", includeSuperclasses = true)
                        val verticalBias = KavaMemberLookup.fieldOrNull(lpClass, "verticalBias", includeSuperclasses = true)
                        val parentId = 0 // ConstraintLayout.LayoutParams.PARENT_ID
                        val unset = -1 // ConstraintLayout.LayoutParams.UNSET
                        if (topToTop != null && bottomToBottom != null && topToBottom != null && bottomToTop != null &&
                            (topToTop.getInt(lp) != parentId || bottomToBottom.getInt(lp) != parentId ||
                                topToBottom.getInt(lp) != unset || bottomToTop.getInt(lp) != unset)) {
                            topToTop.setInt(lp, parentId)
                            bottomToBottom.setInt(lp, parentId)
                            topToBottom.setInt(lp, unset)
                            bottomToTop.setInt(lp, unset)
                            verticalBias?.setFloat(lp, 0.5f)
                            child.layoutParams = lp
                        }
                    }
                }
            }
        }
    }

    private fun hasSuperclassNamed(instance: Any, className: String): Boolean =
        generateSequence<Class<*>>(instance.javaClass) { it.superclass }.any { it.name == className }
    /**
     * 逐帧核对数量角标：深度有界、不分配，只对尚未着色（或被宿主重设过）的角标写入。
     * 宿主的 tab 项结构很浅，限定深度避免任何异常层级让这条逐帧路径变成整树递归。
     */
    internal fun syncCountBadges(group: ViewGroup, style: HostDockBadgeStyle, depth: Int = 0) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is TextView) {
                if (HostDockBadgePolicy.isCountBadge(resourceName(child, child.id))) HostDockBadgeAppearance.apply(child, style)
            } else if (child is ViewGroup && depth < MAX_BADGE_DEPTH) syncCountBadges(child, style, depth + 1)
        }
    }

    private const val MAX_BADGE_DEPTH = 4

    /**
     * 彻底剥离宿主所有官方背景、分割线、并清除按压阴影残余。
     *
     * [badge] 非空（「角标使用强调色」已开启）时，数量角标不再被剥掉背景，而是染成强调色。
     */
    fun stripAllHostArtifacts(view: View, isRoot: Boolean = true, badge: HostDockBadgeStyle? = null) {
        if (view is HostBottomBarDockLayer || view is HostGlowView) return

        val resName = resourceName(view, view.id)
        // 发布按钮整棵子树交给宿主管理：日夜底色、白色加号、远程皮肤和 SVGA 动画
        // 使用同一套原版换肤逻辑，不能只给普通加号重染或清掉它的 GradientDrawable。
        if (resName == "home_publish_icon" || resName == "publish_root" ||
            view.javaClass.simpleName == "HomeTabPublishView") return
        if (badge != null && view is TextView && HostDockBadgePolicy.isCountBadge(resName)) {
            HostDockBadgeAppearance.apply(view, badge)
            return
        }

        // 保留宿主 TabHost 的玻璃背景，清除其余子 View 的官方底色。
        if (!isRoot && view.background != null) {
            view.background = null
        }
        if (view.foreground != null) {
            view.foreground = null
        }
        (view as? FrameLayout)?.foreground = null
        if (view.isPressed) {
            view.isPressed = false
        }

        // 彻底移除官方分割线
        if (resName.contains("divider") || (view !is ViewGroup && (view.height in 1..4 || view.layoutParams?.height in 1..4))) {
            if (view.visibility != View.GONE) view.visibility = View.GONE
            if (view.alpha != 0f) view.alpha = 0f
            if (view.layoutParams?.height != 0) view.layoutParams?.height = 0
        }

        // 彻底隐藏官方底栏底图与非 icon 纯色遮罩
        if (HostChromeArtwork.isBackdrop(resName) || resName.contains("bg") && view !is ViewGroup) {
            if (view.visibility != View.GONE) view.visibility = View.GONE
            if (view.alpha != 0f) view.alpha = 0f
            (view as? android.widget.ImageView)?.setImageDrawable(null)
        }

        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                stripAllHostArtifacts(view.getChildAt(i), isRoot = false, badge = badge)
            }
        }
    }
}

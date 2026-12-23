// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.InjectedUiMessages
import io.github.jichuo1.meguviz.android.extensions.removeSelf
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/**
 * 页面内 B 站播放器风格提示浮层；撤销期限与关闭抑制由播放控制器维护，不建立第二套计时器。
 *
 * - **横屏详情页**：跳过与撤销统一贴合右下角、进度条上方一点，不遮挡进度条与底栏操作，旋转实时重定位；
 * - **竖屏详情页**：跳过与撤销统一贴合视频画幅正下方外侧右侧（实测可见视频渲染层底边，兜底 16:9 画幅），0% 遮挡视频画面；
 * - **竖屏短视频（[Placement.STORY]）**：跳过与撤销统一展示在右下角并避开底部进度条与系统栏；
 * - 右侧提供轻量「×」关闭按钮，点击仅收起当前提示而不拦截容器其余区域的宿主手势。
 */
internal class SponsorHintOverlay(
    root: FrameLayout,
    private val placement: Placement = Placement.DETAIL,
    private val onDismiss: () -> Unit = {},
    private val action: (SponsorPlaybackController.Hint) -> Unit
) {
    enum class Placement { DETAIL, STORY }

    private val root = WeakReference(root)
    private var widget = WeakReference<View>(null)
    private var messageView = WeakReference<TextView>(null)
    private var layoutListener: View.OnLayoutChangeListener? = null
    private var lastSpec: SponsorHintLayoutPolicy.Spec? = null
    private var seekBarOverlayTopPx: Int? = null
    private var shown = SponsorPlaybackController.Hint.NONE
    private val rootLoc = IntArray(2)
    private val videoLoc = IntArray(2)
    private val scanStack = ArrayList<View>(32)
    private val scanDepth = ArrayList<Int>(32)

    /** 接收活跃进度条（含上方极简标）在根容器中的最上沿坐标，用于横屏高控制栏动态防遮挡。 */
    fun updateSeekBarClearTop(topPx: Int?) {
        if (seekBarOverlayTopPx == topPx) return
        seekBarOverlayTopPx = topPx
        val activeRoot = root.get() ?: return
        val activeWidget = widget.get() ?: return
        if (shown != SponsorPlaybackController.Hint.NONE && activeWidget.parent === activeRoot) {
            applyLayout(activeRoot, activeWidget, shown)
        }
    }

    fun hide() {
        detachLayoutListener()
        if (shown == SponsorPlaybackController.Hint.NONE && widget.get() == null) return
        widget.get()?.removeSelf()
        widget = WeakReference(null)
        messageView = WeakReference(null)
        lastSpec = null
        shown = SponsorPlaybackController.Hint.NONE
    }

    fun render(hint: SponsorPlaybackController.Hint, messages: InjectedUiMessages) {
        if (hint == SponsorPlaybackController.Hint.NONE) {
            hide()
            return
        }
        val root = root.get() ?: return
        val existing = widget.get()
        if (shown == hint && existing?.parent === root) {
            applyLayout(root, existing, hint)
            return
        }
        hide()

        val context = root.context
        val density = context.resources.displayMetrics.density.coerceAtLeast(0.5f)
        fun dp(value: Float): Int = (value * density).roundToInt()
        fun dp(value: Int): Int = (value * density).roundToInt()

        val cornerRadiusPx = dp(8).toFloat()
        val surface = GradientDrawable().apply {
            setColor(COLOR_SURFACE_BG)
            cornerRadius = cornerRadiusPx
            setStroke(dp(0.75f).coerceAtLeast(1), COLOR_SURFACE_STROKE)
        }
        fun itemRipple(rippleColor: Int) = RippleDrawable(
            ColorStateList.valueOf(rippleColor),
            ColorDrawable(Color.TRANSPARENT),
            GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(6).toFloat()
            }
        )

        val minBarHeight = dp(34)
        var boundMessageView: TextView? = null

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = surface
            elevation = dp(2).toFloat()
            minimumHeight = minBarHeight
            // 只消费动作按钮与关闭按钮自己的触摸区域，容器与纯提示文字不截获宿主手势。
            isClickable = false
            isFocusable = false
        }

        if (hint == SponsorPlaybackController.Hint.UNDO) {
            container.setPadding(dp(10), 0, dp(2), 0)
            // 左侧状态微点，呼应进度条商单高亮色
            container.addView(
                View(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(COLOR_ACCENT_DOT)
                    }
                    isClickable = false
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(dp(5), dp(5)).apply { marginEnd = dp(6) }
            )

            val label = TextView(context).apply {
                text = messages.sponsorSkipped
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, TEXT_SIZE_DP)
                setTextColor(COLOR_TEXT_PRIMARY)
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                isClickable = false
                isFocusable = false
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            boundMessageView = label
            container.addView(
                label,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(2) }
            )

            val undoAction = TextView(context).apply {
                text = messages.sponsorUndoAction
                contentDescription = messages.sponsorUndo
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, TEXT_SIZE_DP)
                setTextColor(COLOR_BILI_PINK)
                typeface = Typeface.DEFAULT_BOLD
                includeFontPadding = false
                gravity = Gravity.CENTER
                minHeight = minBarHeight
                minWidth = dp(40)
                setPadding(dp(8), 0, dp(8), 0)
                background = itemRipple(COLOR_RIPPLE_PINK)
                isClickable = true
                isFocusable = true
                // 点击在宿主窗口的 UI 线程分发，逃逸异常会直接杀宿主进程，框架的 PROTECTIVE 兜不住。
                setOnClickListener { HostThreadGuard.run("sponsorblock.hint.click") { if (shown == hint) action(hint) } }
            }
            container.addView(
                undoAction,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, minBarHeight)
            )
        } else {
            container.setPadding(dp(2), 0, dp(2), 0)
            val skipIcon = SkipArrowsDrawable(density).apply {
                setBounds(0, 0, dp(12), dp(9))
            }
            val skipAction = TextView(context).apply {
                text = messages.sponsorSkip
                contentDescription = messages.sponsorSkip
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, TEXT_SIZE_DP)
                setTextColor(COLOR_TEXT_PRIMARY)
                typeface = Typeface.DEFAULT_BOLD
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                minHeight = minBarHeight
                setPadding(dp(8), 0, dp(10), 0)
                compoundDrawablePadding = dp(5)
                setCompoundDrawablesRelative(skipIcon, null, null, null)
                background = itemRipple(COLOR_RIPPLE_PINK)
                isClickable = true
                isFocusable = true
                // 点击在宿主窗口的 UI 线程分发，逃逸异常会直接杀宿主进程，框架的 PROTECTIVE 兜不住。
                setOnClickListener { HostThreadGuard.run("sponsorblock.hint.click") { if (shown == hint) action(hint) } }
            }
            boundMessageView = skipAction
            container.addView(
                skipAction,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, minBarHeight)
            )
        }

        // 细竖向分割线
        container.addView(
            View(context).apply {
                setBackgroundColor(COLOR_DIVIDER)
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(dp(0.75f).coerceAtLeast(1), dp(12))
        )

        // 右侧轻量「×」关闭按钮
        val dismissButton = View(context).apply {
            contentDescription = messages.sponsorDismissHint
            background = RippleDrawable(
                ColorStateList.valueOf(COLOR_RIPPLE_NEUTRAL),
                DismissCrossDrawable(density),
                GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = dp(6).toFloat()
                }
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { HostThreadGuard.run("sponsorblock.hint.dismiss") { if (shown == hint) onDismiss() } }
        }
        container.addView(dismissButton, LinearLayout.LayoutParams(dp(30), minBarHeight))

        messageView = WeakReference(boundMessageView)
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        )
        root.addView(container, lp)
        widget = WeakReference(container)
        shown = hint
        applyLayout(root, container, hint)
        attachLayoutListener(root)
    }

    private fun attachLayoutListener(root: FrameLayout) {
        detachLayoutListener()
        val listener = View.OnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l == oldR - oldL && b - t == oldB - oldT) return@OnLayoutChangeListener
            HostThreadGuard.run("sponsorblock.hint.layout") {
                val activeRoot = this.root.get() ?: return@run
                val activeWidget = widget.get() ?: return@run
                if (shown != SponsorPlaybackController.Hint.NONE && activeWidget.parent === activeRoot) {
                    applyLayout(activeRoot, activeWidget, shown)
                }
            }
        }
        root.addOnLayoutChangeListener(listener)
        layoutListener = listener
    }

    private fun detachLayoutListener() {
        val listener = layoutListener ?: return
        layoutListener = null
        root.get()?.let { activeRoot ->
            runCatching { activeRoot.removeOnLayoutChangeListener(listener) }
        }
    }

    private fun applyLayout(root: FrameLayout, view: View, hint: SponsorPlaybackController.Hint) {
        val context = root.context
        val metrics = context.resources.displayMetrics
        val density = metrics.density.coerceAtLeast(0.5f)
        val windowInsets = ViewCompat.getRootWindowInsets(root)
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val isStory = placement == Placement.STORY
        val isLandscape = if (root.width > 0 && root.height > 0) {
            root.width > root.height
        } else {
            metrics.widthPixels > metrics.heightPixels
        }
        val rootWidthPx = root.width.takeIf { it > 0 } ?: metrics.widthPixels
        val rootHeightPx = root.height.takeIf { it > 0 } ?: metrics.heightPixels
        val portraitVideoBottom = if (!isStory && !isLandscape) findPortraitVideoBottomInRoot(root) else null
        val spec = SponsorHintLayoutPolicy.resolve(
            isStory = isStory,
            isUndo = hint == SponsorPlaybackController.Hint.UNDO,
            isLandscape = isLandscape,
            isRtl = root.layoutDirection == View.LAYOUT_DIRECTION_RTL,
            rootWidthPx = rootWidthPx,
            rootHeightPx = rootHeightPx,
            insetLeftPx = windowInsets?.left ?: 0,
            insetTopPx = windowInsets?.top ?: 0,
            insetRightPx = windowInsets?.right ?: 0,
            insetBottomPx = windowInsets?.bottom ?: 0,
            density = density,
            playerBottomPx = portraitVideoBottom,
            seekBarOverlayTopPx = if (!isStory && isLandscape) seekBarOverlayTopPx else null
        )
        if (spec == lastSpec) return
        lastSpec = spec

        messageView.get()?.let { textView ->
            if (textView.maxWidth != spec.maxTextWidthPx) {
                textView.maxWidth = spec.maxTextWidthPx
            }
        }
        val verticalGravity = when (spec.vertical) {
            SponsorHintLayoutPolicy.VerticalAlign.TOP -> Gravity.TOP
            SponsorHintLayoutPolicy.VerticalAlign.BOTTOM -> Gravity.BOTTOM
        }
        val horizontalGravity = when (spec.horizontal) {
            SponsorHintLayoutPolicy.HorizontalAlign.CENTER -> Gravity.CENTER_HORIZONTAL
            SponsorHintLayoutPolicy.HorizontalAlign.END -> Gravity.END
        }
        val lp = (view.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.gravity = verticalGravity or horizontalGravity
        lp.marginStart = spec.marginStartPx
        lp.marginEnd = spec.marginEndPx
        lp.topMargin = spec.topMarginPx
        lp.bottomMargin = spec.bottomMarginPx
        view.layoutParams = lp
    }

    /**
     * 在竖屏详情页中有界探测面积最大的可见视频渲染面（`SurfaceView` / `TextureView`），
     * 返回其底边相对根容器的 Y 坐标，使提示条一像素不差地贴合在真实画幅正下方，全版本零反射通用。
     */
    private fun findPortraitVideoBottomInRoot(root: FrameLayout): Int? {
        val rootW = root.width
        val rootH = root.height
        if (rootW <= 0 || rootH <= 0) return null
        root.getLocationInWindow(rootLoc)
        scanStack.clear()
        scanDepth.clear()
        scanStack.add(root)
        scanDepth.add(0)
        var bestArea = 0L
        var bestBottom: Int? = null
        var visited = 0
        val activeWidget = widget.get()

        while (scanStack.isNotEmpty() && visited < MAX_VIDEO_SCAN_NODES) {
            val lastIdx = scanStack.size - 1
            val current = scanStack.removeAt(lastIdx)
            val depth = scanDepth.removeAt(lastIdx)
            visited++
            if (current === activeWidget || current.visibility != View.VISIBLE || current.alpha < 0.1f) continue

            if ((current is SurfaceView || current is TextureView) &&
                current.isShown && current.width > rootW / 2 && current.height > 0
            ) {
                current.getLocationInWindow(videoLoc)
                val relTop = videoLoc[1] - rootLoc[1]
                val relBottom = relTop + current.height
                if (relTop in -current.height..rootH && relBottom in 1..rootH) {
                    val area = current.width.toLong() * current.height.toLong()
                    if (area > bestArea) {
                        bestArea = area
                        bestBottom = relBottom
                    }
                }
                continue
            }

            if (depth >= MAX_VIDEO_SCAN_DEPTH || current !is ViewGroup) continue
            val simpleName = current.javaClass.simpleName
            if (simpleName.contains("RecyclerView") && !simpleName.contains("ViewPager")) continue
            for (index in 0 until current.childCount) {
                val child = current.getChildAt(index) ?: continue
                if (child.visibility == View.VISIBLE && child.alpha >= 0.1f) {
                    scanStack.add(child)
                    scanDepth.add(depth + 1)
                }
            }
        }
        scanStack.clear()
        scanDepth.clear()
        return bestBottom
    }

    /** 矢量双三角快进图标（B 站粉），无宿主资源依赖。 */
    private class SkipArrowsDrawable(private val density: Float) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_BILI_PINK
        }
        private val path = Path()

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val triW = w * 0.46f
            val midY = h * 0.5f
            val vInset = 0.5f * density
            path.reset()
            // 第一个三角
            path.moveTo(0f, vInset)
            path.lineTo(triW, midY)
            path.lineTo(0f, h - vInset)
            path.close()
            // 第二个三角
            val offsetX = w - triW
            path.moveTo(offsetX, vInset)
            path.lineTo(w, midY)
            path.lineTo(offsetX, h - vInset)
            path.close()
            canvas.drawPath(path, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /** 矢量抗锯齿「×」关闭图标，居中绘制于关闭热区内部。 */
    private class DismissCrossDrawable(private val density: Float) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.4f * density
            strokeCap = Paint.Cap.ROUND
            color = COLOR_DISMISS_ICON
        }

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = bounds.exactCenterX()
            val cy = bounds.exactCenterY()
            val half = (4.2f * density).coerceAtMost(minOf(w, h) * 0.3f)
            canvas.drawLine(cx - half, cy - half, cx + half, cy + half, paint)
            canvas.drawLine(cx + half, cy - half, cx - half, cy + half, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private companion object {
        private const val TEXT_SIZE_DP = 12f
        private const val MAX_VIDEO_SCAN_NODES = 320
        private const val MAX_VIDEO_SCAN_DEPTH = 18
        // B 站播放器暗色半透明浮层配色、品牌粉与暖金状态锚点
        private const val COLOR_SURFACE_BG = 0xCC18191C.toInt()
        private const val COLOR_SURFACE_STROKE = 0x2BFFFFFF
        private const val COLOR_DIVIDER = 0x29FFFFFF
        private const val COLOR_TEXT_PRIMARY = 0xF2FFFFFF.toInt()
        private const val COLOR_BILI_PINK = 0xFFFB7299.toInt()
        private const val COLOR_ACCENT_DOT = 0xFFFFB838.toInt()
        private const val COLOR_DISMISS_ICON = 0xB8FFFFFF.toInt()
        private const val COLOR_RIPPLE_PINK = 0x33FB7299
        private const val COLOR_RIPPLE_NEUTRAL = 0x2EFFFFFF
    }
}

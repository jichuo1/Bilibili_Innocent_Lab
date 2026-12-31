// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.overlays

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostSystemBarsAppearance
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.lumen.coacervation.engine.motion.LumenEasing
import com.lumen.coacervation.engine.motion.modal.ModalBackdropBlur
import com.lumen.coacervation.engine.widget.BubbleDrawable

/** 引擎绘制外壳；宿主适配保留原来的定位、独立文字层与 200/150ms 进退场。 */
internal class HostCopyBubble(private val activity: Activity, private val anchor: View,
    private val content: TextView, private val light: Boolean, private val outlined: Boolean,
    private val backdropBlurEnabled: Boolean = false,
    private val touchWindowX: Float = Float.NaN,
    private val touchWindowY: Float = Float.NaN,
    private val preferTouchAnchor: Boolean = false) {
    private val density = activity.resources.displayMetrics.density
    private var released = false
    private var closing = false
    private var registered = false
    private var animation: Animator? = null
    private var backdropBlur: ModalBackdropBlur? = null
    private var backdropBlurProgress = 0f
    private var contentScroller: HostCopyBubbleScroller? = null
    private lateinit var surface: BubbleDrawable
    private lateinit var body: LinearLayout
    var onClosed: () -> Unit = {}
    val dialog = object : Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar) {
        override fun dismiss() {
            clearBackdropBlur()
            try { super.dismiss() } finally { release() }
        }
    }
    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityDestroyed(owner: Activity) = HostThreadGuard.run("host.copy_bubble.destroy") {
            if (owner === activity) dialog.dismiss()
        }
        override fun onActivityCreated(owner: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(owner: Activity) = Unit
        override fun onActivityResumed(owner: Activity) = Unit
        override fun onActivityPaused(owner: Activity) = Unit
        override fun onActivityStopped(owner: Activity) = Unit
        override fun onActivitySaveInstanceState(owner: Activity, state: Bundle) = Unit
    }

    fun show() {
        try {
            val metrics = activity.resources.displayMetrics
            val hostDecor = activity.window?.decorView
            val bounds = if (Build.VERSION.SDK_INT >= 30)
                runCatching { activity.windowManager.currentWindowMetrics.bounds }.getOrNull() else null
            val width = hostDecor?.width?.takeIf { it > 0 }
                ?: bounds?.width()?.takeIf { it > 0 }
                ?: metrics.widthPixels
            val height = hostDecor?.height?.takeIf { it > 0 }
                ?: bounds?.height()?.takeIf { it > 0 }
                ?: metrics.heightPixels
            val safeInsets = (ViewCompat.getRootWindowInsets(anchor)
                ?: hostDecor?.let(ViewCompat::getRootWindowInsets))
                ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val safeLeft = safeInsets?.left ?: 0
            val safeTop = safeInsets?.top ?: 0
            val safeRight = safeInsets?.right ?: 0
            val safeBottom = safeInsets?.bottom ?: 0
            val safeWidth = (width - safeLeft - safeRight).coerceAtLeast(0)
            val horizontalChrome = dp(36) + dp(16)
            val maxInnerWidth = (safeWidth - horizontalChrome).coerceAtLeast(1)
            val maxContentWidth = minOf(
                HostCopyBubblePlacement.maxContentWidth(
                    safeWidth = safeWidth,
                    density = density,
                    anchorWidth = if (anchor.isShown) anchor.width else 0,
                    chromeHorizontal = horizontalChrome
                ),
                maxInnerWidth
            )
            body = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(14), dp(18), dp(14))
                addView(TextView(activity).apply {
                    setText(content.text, TextView.BufferType.SPANNABLE)
                    textSize = 15f
                    setLineSpacing(dp(3).toFloat(), 1f)
                    maxLines = 12
                    maxWidth = maxContentWidth
                    alpha = 0f
                })
            }
            content.maxWidth = maxContentWidth
            content.setTextColor(if (light) 0xFF1C1B1F.toInt() else 0xFFE8E8E8.toInt())
            body.measure(
                View.MeasureSpec.makeMeasureSpec(safeWidth.coerceAtLeast(1), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val measuredWidth = body.measuredWidth.coerceAtLeast(1)
            val measuredHeight = body.measuredHeight.coerceAtLeast(1)
            val location = resolveAnchorInHostWindow(anchor, hostDecor)
            val tailWidth = dp(12).toFloat()
            val radius = 14f * density
            val placement = HostCopyBubblePlacement.resolve(
                anchorX = location[0],
                anchorY = location[1],
                anchorWidth = anchor.width,
                anchorHeight = anchor.height,
                shown = anchor.isShown,
                bubbleWidth = measuredWidth,
                bubbleHeight = measuredHeight,
                screenWidth = width,
                screenHeight = height,
                lead = dp(16),
                gap = dp(4),
                margin = dp(8),
                tailWidth = tailWidth,
                cornerRadius = radius,
                safeLeft = safeLeft,
                safeTop = safeTop,
                safeRight = safeRight,
                safeBottom = safeBottom,
                touchX = touchWindowX,
                touchY = touchWindowY,
                touchHalfHeight = (HostCopyBubblePlacement.TOUCH_ANCHOR_HALF_HEIGHT_DP * density).toInt(),
                preferTouchAnchor = preferTouchAnchor
            )
            val x = placement.x
            val y = placement.y
            surface = BubbleDrawable(
                if (light) Color.WHITE else 0xFF2A2B2E.toInt(),
                tailWidth,
                if (placement.placedBelow) dp(6).toFloat() else 0f,
                radius,
                placement.tailOffset,
                if (outlined) Color.BLACK else 0,
                if (outlined) dp(1).toFloat() else 0f
            )
            body.background = surface
            val root = FrameLayout(activity).apply {
                clipChildren = false
                clipToPadding = false
                addView(body, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            body.x = x; body.y = y
            content.x = x + dp(18); content.y = y + dp(14)
            root.defaultFocusHighlightEnabled = false
            body.defaultFocusHighlightEnabled = false
            content.defaultFocusHighlightEnabled = false
            body.setOnClickListener { }
            content.setOnClickListener { }
            root.setOnClickListener { closeAnimated() }
            contentScroller = HostCopyBubbleScroller(content) {
                !released && !closing && content.isTextSelectable
            }.also(HostCopyBubbleScroller::attach)
            dialog.setOwnerActivity(activity)
            prepareWindow(beforeContent = true)
            dialog.setContentView(root)
            var fitAncestor = root.parent as? View
            while (fitAncestor != null && fitAncestor !== dialog.window?.decorView) {
                fitAncestor.fitsSystemWindows = false
                fitAncestor.setPadding(0, 0, 0, 0)
                fitAncestor = fitAncestor.parent as? View
            }
            dialog.setCanceledOnTouchOutside(false)
            prepareWindow()
            activity.application.registerActivityLifecycleCallbacks(lifecycle)
            registered = true
            surface.scale = .9f; surface.strokeAlpha = 0f
            body.alpha = 0f; content.alpha = 0f
            content.setTextIsSelectable(false)
            dialog.show()
            prepareWindow()
            backdropBlur = createBackdropBlur()
            backdropBlurProgress = 0f
            enter()
        } catch (error: Throwable) { dialog.dismiss(); throw error }
    }

    private fun prepareWindow(beforeContent: Boolean = false) {
        dialog.window?.apply {
            if (beforeContent) {
                requestFeature(Window.FEATURE_NO_TITLE)
                return@apply
            }
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0f)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setElevation(0f)
            addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            @Suppress("DEPRECATION")
            clearFlags(
                WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
                    WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION
            )
            WindowCompat.setDecorFitsSystemWindows(this, false)
            if (Build.VERSION.SDK_INT < 35) {
                @Suppress("DEPRECATION")
                statusBarColor = Color.TRANSPARENT
                @Suppress("DEPRECATION")
                navigationBarColor = Color.TRANSPARENT
            }
            if (Build.VERSION.SDK_INT >= 29) {
                isStatusBarContrastEnforced = false
                isNavigationBarContrastEnforced = false
            }
            if (Build.VERSION.SDK_INT >= 28) {
                attributes = attributes.apply {
                    layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 30) {
                attributes = attributes.apply { fitInsetsTypes = 0 }
            }
            decorView.setBackgroundColor(Color.TRANSPARENT)
            decorView.elevation = 0f
            syncSystemBarsAppearance(this)
        }
    }

    private fun syncSystemBarsAppearance(dialogWindow: Window) {
        val hostWindow = activity.window ?: return
        val hostDecor = hostWindow.decorView
        if (Build.VERSION.SDK_INT >= 30) {
            val mask = HostSystemBarsAppearance.readSystemBarsLightMask(hostDecor)
            val lightStatus: Boolean
            val lightNav: Boolean
            if (mask >= 0) {
                lightStatus = (mask and HostSystemBarsAppearance.MASK_LIGHT_STATUS) != 0
                lightNav = (mask and HostSystemBarsAppearance.MASK_LIGHT_NAV) != 0
            } else {
                val hostBars = WindowCompat.getInsetsController(hostWindow, hostDecor)
                lightStatus = hostBars.isAppearanceLightStatusBars
                lightNav = hostBars.isAppearanceLightNavigationBars
            }
            WindowCompat.getInsetsController(dialogWindow, dialogWindow.decorView).apply {
                isAppearanceLightStatusBars = lightStatus
                isAppearanceLightNavigationBars = lightNav
            }
        } else {
            @Suppress("DEPRECATION")
            val hostVis = hostDecor.systemUiVisibility or hostDecor.windowSystemUiVisibility
            @Suppress("DEPRECATION")
            val mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            @Suppress("DEPRECATION")
            dialogWindow.decorView.systemUiVisibility =
                (dialogWindow.decorView.systemUiVisibility and mask.inv()) or (hostVis and mask)
        }
    }

    private fun enter() {
        animation = AnimatorSet().apply {
            playTogether(ValueAnimator.ofFloat(.9f, 1f).apply {
                addUpdateListener {
                    HostThreadGuard.run("host.copy_bubble.frame") {
                        surface.scale = (it.animatedValue as? Float) ?: return@run
                        val progress = it.animatedFraction
                        backdropBlurProgress = progress
                        backdropBlur?.apply(progress)
                    }
                }
            }, ObjectAnimator.ofFloat(body, View.ALPHA, 0f, 1f), ObjectAnimator.ofFloat(content, View.ALPHA, 0f, 1f))
            duration = 200L
            interpolator = LumenEasing.standardDecelerate()
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = HostThreadGuard.run("host.copy_bubble.enter_end") {
                    if (released || closing) return@run
                    backdropBlurProgress = 1f
                    backdropBlur?.apply(1f)
                    content.setTextIsSelectable(true)
                    this@HostCopyBubble.animation = ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = 120L
                        interpolator = LumenEasing.standardDecelerate()
                        addUpdateListener {
                            HostThreadGuard.run("host.copy_bubble.frame") {
                                surface.strokeAlpha = (it.animatedValue as? Float) ?: return@run
                            }
                        }
                        start()
                    }
                }
            })
        }
        animation?.start()
    }

    private fun closeAnimated() {
        if (released || closing) return
        closing = true
        cancelAnimation()
        contentScroller?.stop()
        content.setTextIsSelectable(false)
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        val exitBlurStart = backdropBlurProgress
        val exitAnimators = mutableListOf<Animator>(
            ValueAnimator.ofFloat(surface.scale, .92f).apply {
                duration = 150L
                addUpdateListener {
                    HostThreadGuard.run("host.copy_bubble.frame") {
                        surface.scale = (it.animatedValue as? Float) ?: return@run
                    }
                }
            },
            ObjectAnimator.ofFloat(body, View.ALPHA, 0f).apply { duration = 150L },
            ObjectAnimator.ofFloat(content, View.ALPHA, 0f).apply { duration = 150L },
            ValueAnimator.ofFloat(surface.strokeAlpha, 0f).apply {
                duration = 100L
                addUpdateListener {
                    HostThreadGuard.run("host.copy_bubble.frame") {
                        surface.strokeAlpha = (it.animatedValue as? Float) ?: return@run
                    }
                }
            }
        )
        if (backdropBlur != null && exitBlurStart > 0f) {
            exitAnimators += ValueAnimator.ofFloat(exitBlurStart, 0f).apply {
                duration = 150L
                addUpdateListener {
                    HostThreadGuard.run("host.copy_bubble.frame") {
                        val progress = (it.animatedValue as? Float) ?: return@run
                        backdropBlurProgress = progress
                        backdropBlur?.apply(progress)
                    }
                }
            }
        }
        animation = AnimatorSet().apply {
            playTogether(exitAnimators)
            interpolator = LumenEasing.standardAccelerate()
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) =
                    HostThreadGuard.run("host.copy_bubble.exit_end") { dialog.dismiss() }
            })
        }
        animation?.start()
    }

    private fun createBackdropBlur(): ModalBackdropBlur? {
        if (!backdropBlurEnabled) return null
        val dialogWindow = dialog.window ?: return null
        val secureFlag = WindowManager.LayoutParams.FLAG_SECURE
        if (dialogWindow.attributes.flags and secureFlag != 0) return null
        if ((activity.window?.attributes?.flags ?: 0) and secureFlag != 0) return null
        return ModalBackdropBlur.createOrNull(
            window = dialogWindow,
            userEnabled = true,
            materialYouSkin = true,
            density = density
        )
    }

    private fun clearBackdropBlur() {
        backdropBlur?.clear()
        backdropBlur = null
        backdropBlurProgress = 0f
    }

    private fun cancelAnimation() {
        animation?.removeAllListeners()
        animation?.cancel()
        animation = null
    }

    private fun release() {
        if (released) return
        released = true
        cancelAnimation()
        clearBackdropBlur()
        contentScroller?.release()
        contentScroller = null
        if (registered) { activity.application.unregisterActivityLifecycleCallbacks(lifecycle); registered = false }
        content.customSelectionActionModeCallback = null
        onClosed()
        onClosed = {}
    }

    private fun dp(value: Int) = (value * density).toInt()

    internal companion object {
        /**
         * 将锚点坐标转换到宿主 Activity 窗口坐标系（与全屏透明 Dialog 同源）：
         * 同窗直接用 `getLocationInWindow`；跨子窗（如 BottomSheetDialog / PopupWindow / 悬浮窗）
         * 通过屏幕坐标差对齐宿主 decorView，消除分窗原点漂移。
         */
        fun resolveAnchorInHostWindow(anchor: View, hostDecor: View?): IntArray {
            if (hostDecor != null && anchor.rootView !== hostDecor &&
                anchor.isAttachedToWindow && hostDecor.isAttachedToWindow
            ) {
                val anchorScreen = IntArray(2)
                val hostScreen = IntArray(2)
                val translated = runCatching {
                    anchor.getLocationOnScreen(anchorScreen)
                    hostDecor.getLocationOnScreen(hostScreen)
                    intArrayOf(
                        anchorScreen[0] - hostScreen[0],
                        anchorScreen[1] - hostScreen[1]
                    )
                }.getOrNull()
                if (translated != null) return translated
            }
            return IntArray(2).also(anchor::getLocationInWindow)
        }
    }
}

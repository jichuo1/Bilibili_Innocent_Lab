// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome

import android.graphics.Outline
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.bottom.HostBottomBarFxConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.bottom.HostDockFitPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostDockClearanceReader
import kotlin.math.roundToInt

/**
 * khome 9.16–9.23 底栏挂在 `CoordinatorLayout` 内的 `WindowAwareComposeView`（`#tab_host`）。
 *
 * 在 `HomeBottomTabContainer -> BiliTheme -> lambda -> BoxWithConstraints -> SubcomposeLayout`
 * 链路里，内层 `SubcomposeLayout` 与主题/高度 lambda 会脱离外层 `HomeBottomTabContainer` 独立重组，
 * 覆盖 Compose 层的 `BOTTOM_OUTER` 修饰器，导致折叠屏等 khome 设备底栏退回满宽贴底。
 *
 * 本类与 [HostKhomeTopFloat] 对称：直接经 [HostChromeValueLedger] 在 View 层接管 `ComposeView`
 * 的胶囊边距、离底抬升、紧凑高度与圆角裁剪，避让区统一以父容器（`CoordinatorLayout`）为基准量测，
 * 避免自身 `bottomMargin` 反向污染 `reservedBelowDp`，并在降级或 `detach` 时无损还原宿主原值。
 */
internal class HostKhomeBottomFloat(
    private val readClearance: (View) -> com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostDockClearance =
        { parent -> HostDockClearanceReader.read(parent, HostDockFitPolicy::bottomDp) },
    private val readSignature: (View) -> Long = HostDockClearanceReader::signature,
    private val ops: HostOps = HostOps.DEFAULT
) {
    internal interface HostOps {
        fun parentOf(view: View): ViewGroup? = runCatching { view.parent as? ViewGroup }.getOrNull()
        fun widthOf(view: View): Int = view.width
        fun heightOf(view: View): Int = view.height
        fun topOf(view: View): Int = view.top
        fun bottomOf(view: View): Int = view.bottom
        fun paddingLeftOf(view: View): Int = view.paddingLeft
        fun paddingRightOf(view: View): Int = view.paddingRight
        fun paddingStartOf(view: View): Int = view.paddingStart
        fun paddingEndOf(view: View): Int = view.paddingEnd
        fun isPaddingRelative(view: View): Boolean = view.isPaddingRelative
        fun layoutDirectionOf(view: View): Int = view.layoutDirection
        fun layoutParamsOf(view: View): ViewGroup.LayoutParams? = view.layoutParams
        fun setLayoutParams(view: View, params: ViewGroup.LayoutParams) { view.layoutParams = params }
        fun setRelativeMargins(lp: ViewGroup.MarginLayoutParams, start: Int, end: Int) {
            lp.marginStart = start
            lp.marginEnd = end
        }
        fun outlineOf(view: View): ViewOutlineProvider? = view.outlineProvider
        fun setOutline(view: View, provider: ViewOutlineProvider?) { view.outlineProvider = provider }
        fun clipToOutlineOf(view: View): Boolean = view.clipToOutline
        fun setClipToOutline(view: View, clip: Boolean) { view.clipToOutline = clip }
        fun elevationOf(view: View): Float = view.elevation
        fun setElevation(view: View, value: Float) { view.elevation = value }
        fun alphaOf(view: View): Float = view.alpha
        fun setAlpha(view: View, value: Float) { view.alpha = value }

        companion object {
            val DEFAULT = object : HostOps {}
        }
    }

    internal data class Target(val host: ViewGroup, val parent: ViewGroup)

    internal data class MarginSpec(
        val left: Int,
        val right: Int,
        val bottom: Int,
        val height: Int
    )

    private class FitMemo(
        val hostIdentity: Int,
        val parentIdentity: Int,
        val signature: Long,
        val tabCount: Int,
        val density: Float,
        val fontScale: Float,
        val isRtl: Boolean,
        val compact: Boolean,
        val iconOnly: Boolean,
        val liquidGlass: Boolean,
        val hasGarb: Boolean,
        val applied: MarginSpec
    )

    private val capsuleOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            if (view.width > 0 && view.height > 0) {
                outline.setRoundRect(0, 0, view.width, view.height, view.height / 2f)
            }
        }
    }

    private val margins = HostChromeValueLedger<ViewGroup, MarginSpec>(
        read = { view ->
            val lp = ops.layoutParamsOf(view) as? ViewGroup.MarginLayoutParams
            if (lp == null) MarginSpec(0, 0, 0, ViewGroup.LayoutParams.WRAP_CONTENT)
            else MarginSpec(lp.leftMargin, lp.rightMargin, lp.bottomMargin, lp.height)
        },
        write = { view, spec ->
            val lp = ops.layoutParamsOf(view) as? ViewGroup.MarginLayoutParams ?: return@HostChromeValueLedger
            val isRtl = ops.layoutDirectionOf(view) == View.LAYOUT_DIRECTION_RTL
            lp.height = spec.height
            lp.leftMargin = spec.left
            lp.rightMargin = spec.right
            ops.setRelativeMargins(lp, if (isRtl) spec.right else spec.left, if (isRtl) spec.left else spec.right)
            lp.bottomMargin = spec.bottom
            ops.setLayoutParams(view, lp)
        }
    )
    private val outlines = HostChromeValueLedger<ViewGroup, ViewOutlineProvider?>(
        read = ops::outlineOf,
        write = ops::setOutline
    )
    private val clips = HostChromeValueLedger<ViewGroup, Boolean>(
        read = ops::clipToOutlineOf,
        write = ops::setClipToOutline
    )
    private val elevations = HostChromeValueLedger<ViewGroup, Float>(
        read = ops::elevationOf,
        write = ops::setElevation
    )
    private val alphas = HostChromeValueLedger<ViewGroup, Float>(
        read = ops::alphaOf,
        write = ops::setAlpha
    )

    private var memo: FitMemo? = null
    private var managed = false

    val isManaged: Boolean get() = managed

    fun canManage(owner: View): Boolean = locate(owner, ops) != null

    /**
     * 同步底栏宿主 `ComposeView` 的悬浮胶囊几何；属性未变时零写入。
     * 返回 true 表示当前宿主已由 View 层托管（Compose `BOTTOM_OUTER` 不应再叠加内缩）。
     */
    fun sync(
        owner: View,
        config: HostBottomBarFxConfig,
        tabCount: Int,
        hasGarb: Boolean
    ): Boolean {
        if (!config.liquidGlass) {
            restore()
            return false
        }
        val target = locate(owner, ops) ?: run {
            if (managed) restore()
            return false
        }
        val host = target.host
        val parent = target.parent
        val density = host.resources?.displayMetrics?.density?.takeIf { it.isFinite() && it > 0f }
            ?: owner.resources?.displayMetrics?.density?.takeIf { it.isFinite() && it > 0f }
            ?: return false
        val fontScale = host.resources?.configuration?.fontScale ?: 1f
        val isRtl = ops.layoutDirectionOf(host) == View.LAYOUT_DIRECTION_RTL
        val count = tabCount.coerceAtLeast(1)
        val signature = readSignature(parent)
        val hostId = System.identityHashCode(host)
        val parentId = System.identityHashCode(parent)

        val cached = memo
        val desired = if (cached != null &&
            cached.hostIdentity == hostId &&
            cached.parentIdentity == parentId &&
            cached.signature == signature &&
            cached.tabCount == count &&
            cached.density == density &&
            cached.fontScale == fontScale &&
            cached.isRtl == isRtl &&
            cached.compact == config.compact &&
            cached.iconOnly == config.iconOnly &&
            cached.liquidGlass == config.liquidGlass &&
            cached.hasGarb == hasGarb
        ) {
            cached.applied
        } else {
            val parentWidth = ops.widthOf(parent).takeIf { it > 0 }
                ?: host.resources?.displayMetrics?.widthPixels
                ?: owner.resources?.displayMetrics?.widthPixels
                ?: 0
            if (parentWidth <= 0) return managed
            val hPadding = if (ops.isPaddingRelative(parent)) ops.paddingStartOf(parent) + ops.paddingEndOf(parent)
                else ops.paddingLeftOf(parent) + ops.paddingRightOf(parent)
            val availableWidth = (parentWidth - hPadding).coerceAtLeast(0)
            if (availableWidth <= 0) return managed
            val clearance = readClearance(parent)
            val fit = HostDockFitPolicy.fit(config, availableWidth / density, count, clearance, fontScale, isRtl)
            val heightPx = targetHeightPx(config, fit.heightDp, hasGarb, density)
            val marginStart = (fit.marginStartDp * density).roundToInt().coerceAtLeast(0)
            val marginEnd = (fit.marginEndDp * density).roundToInt().coerceAtLeast(0)
            val marginLeft = if (isRtl) marginEnd else marginStart
            val marginRight = if (isRtl) marginStart else marginEnd
            val bottomMargin = (fit.bottomDp * density).roundToInt().coerceAtLeast(0)
            MarginSpec(marginLeft, marginRight, bottomMargin, heightPx).also { spec ->
                memo = FitMemo(
                    hostIdentity = hostId,
                    parentIdentity = parentId,
                    signature = signature,
                    tabCount = count,
                    density = density,
                    fontScale = fontScale,
                    isRtl = isRtl,
                    compact = config.compact,
                    iconOnly = config.iconOnly,
                    liquidGlass = config.liquidGlass,
                    hasGarb = hasGarb,
                    applied = spec
                )
            }
        }

        restoreAllExcept(host)
        margins.apply(host) { base ->
            desired.copy(height = if (desired.height > 0) desired.height else base.height)
        }
        outlines.apply(host) { capsuleOutline }
        clips.apply(host) { true }
        elevations.apply(host) { 0f }
        // 仅修正真机残留的近似不透明 alpha（如 0.98f），不干扰宿主淡出隐藏动画（alpha < 0.9f）。
        val currentAlpha = ops.alphaOf(host)
        if (currentAlpha >= RESIDUAL_ALPHA_FLOOR && currentAlpha < 1f) {
            alphas.apply(host) { 1f }
        }
        managed = true
        return true
    }

    /** 仅还原仍由模块持有的宿主属性；宿主在此期间改写过的值保持不动。 */
    fun restore(): Boolean {
        var changed = margins.restoreAll()
        changed = outlines.restoreAll() || changed
        changed = clips.restoreAll() || changed
        changed = elevations.restoreAll() || changed
        changed = alphas.restoreAll() || changed
        memo = null
        managed = false
        return changed
    }

    private fun restoreAllExcept(host: ViewGroup) {
        margins.restoreAll(except = host)
        outlines.restoreAll(except = host)
        clips.restoreAll(except = host)
        elevations.restoreAll(except = host)
        alphas.restoreAll(except = host)
    }

    companion object {
        /**
         * 9.22.0 实证（`HomeBottomTabItemView.kt:56`）：个性装扮底栏图标固定为 `60dp × 45dp`。
         * 无字紧缩档默认 `44dp` 会让 `45dp` 装扮图标上下边缘紧贴/轻裁于圆角轮廓；
         * 仅在已装配个性装扮时将胶囊高度下限保底至 `48dp`（图文紧缩档 `56dp`），无装扮时严格保留 `44dp`。
         */
        internal const val GARB_ICON_ONLY_MIN_HEIGHT_DP = 48f
        internal const val GARB_LABELED_MIN_HEIGHT_DP = 56f
        private const val RESIDUAL_ALPHA_FLOOR = 0.9f

        internal fun targetHeightPx(
            config: HostBottomBarFxConfig,
            fitHeightDp: Float,
            hasGarb: Boolean,
            density: Float
        ): Int {
            if (!config.compact && !config.iconOnly) return 0
            val effectiveDp = if (hasGarb) {
                val floor = if (config.iconOnly) GARB_ICON_ONLY_MIN_HEIGHT_DP else GARB_LABELED_MIN_HEIGHT_DP
                maxOf(fitHeightDp, floor)
            } else {
                fitHeightDp
            }
            return (effectiveDp * density).roundToInt().coerceAtLeast(1)
        }

        /**
         * 定位 [owner]（`AndroidComposeView`）外层的底栏 `ComposeView`（如 `WindowAwareComposeView`）
         * 及其带 `MarginLayoutParams` 的父容器（如 `CoordinatorLayout`）。
         * 拒绝竖向侧边栏与上半屏顶栏容器，避免误改非底栏布局。
         */
        fun locate(owner: View, ops: HostOps = HostOps.DEFAULT): Target? {
            val host = ops.parentOf(owner) ?: return null
            if (!host.javaClass.name.contains("ComposeView")) return null
            val parent = ops.parentOf(host) ?: return null
            if (ops.layoutParamsOf(host) !is ViewGroup.MarginLayoutParams) return null
            val hostW = ops.widthOf(host)
            val hostH = ops.heightOf(host)
            if (hostW > 0 && hostH > 0 && hostH > hostW) return null
            val parentH = ops.heightOf(parent)
            if (parentH > 0 && hostH > 0 && ops.bottomOf(host) > 0 && ops.topOf(host) < parentH / 2) return null
            return Target(host, parent)
        }
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.top

import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.ScrollView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostListTopAnchorGuard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostRecyclerAccess
import java.lang.ref.WeakReference

/**
 * 读取宿主列表的原始内容坐标，视觉层的 translationY 不参与计算。
 * RecyclerView 来自宿主 ClassLoader，不能依靠模块的 RecyclerView 类型转换。
 * 弱持有宿主 View 且实时经 [HostRecyclerAccess] 读取当前 LayoutManager，
 * 既避免泄漏视图树，也避免折叠屏/横竖屏动态替换 LayoutManager 后粘滞旧实例。
 */
internal class HostTopListPosition(view: View) {
    private val viewRef = WeakReference(view)
    val view: View? get() = viewRef.get()

    /** 预绘制每帧读取且只在当帧消费：复用同一实例，不逐帧分配。 */
    class Edge {
        var distance = 0f
        var firstRowExtent = Float.POSITIVE_INFINITY
        var hasFirstItem = false
        var firstItemDecoratedTop = Int.MIN_VALUE
    }
    private val reusableEdge = Edge()

    private fun edgeOf(
        distance: Float,
        firstRowExtent: Float = Float.POSITIVE_INFINITY,
        hasFirstItem: Boolean = false,
        firstItemDecoratedTop: Int = Int.MIN_VALUE
    ) = reusableEdge.also {
        it.distance = distance
        it.firstRowExtent = firstRowExtent
        it.hasFirstItem = hasFirstItem
        it.firstItemDecoratedTop = firstItemDecoratedTop
    }

    fun edge(): Edge? = runCatching {
        val currentView = viewRef.get() ?: return@runCatching null
        if (currentView is ScrollView) return@runCatching edgeOf(currentView.scrollY.coerceAtLeast(0).toFloat())
        val children = currentView as? ViewGroup ?: return@runCatching null
        if (children.childCount == 0) return@runCatching null
        if (currentView is AbsListView) {
            if (currentView.firstVisiblePosition != 0) return@runCatching edgeOf(Float.POSITIVE_INFINITY)
            val first = currentView.getChildAt(0)
            val distance = if (currentView.canScrollVertically(-1)) (currentView.paddingTop - first.top).coerceAtLeast(0) else 0
            return@runCatching edgeOf(
                distance = distance.toFloat(),
                firstRowExtent = (first.height + currentView.paddingTop).toFloat(),
                hasFirstItem = true,
                firstItemDecoratedTop = first.top
            )
        }
        val layoutManager = HostRecyclerAccess.layoutManagerOf(currentView) ?: return@runCatching null
        val methods = HostRecyclerAccess.layoutManagerMethodsOf(layoutManager.javaClass)
        val position = methods.getPosition ?: return@runCatching null
        val decoratedTop = methods.getDecoratedTop ?: return@runCatching null
        val decoratedHeight = methods.getDecoratedMeasuredHeight
        var pendingLayout = false
        for (i in 0 until children.childCount) {
            val child = children.getChildAt(i)
            val index = position.invoke(layoutManager, child) as? Int ?: return@runCatching null
            if (index < 0) pendingLayout = true
            if (index != 0) continue
            val top = decoratedTop.invoke(layoutManager, child) as? Int ?: return@runCatching null
            val height = decoratedHeight?.invoke(layoutManager, child) as? Int ?: child.height
            val distance = if (currentView.canScrollVertically(-1)) (currentView.paddingTop - top).coerceAtLeast(0) else 0
            return@runCatching edgeOf(
                distance = distance.toFloat(),
                firstRowExtent = (height + currentView.paddingTop).coerceAtLeast(1).toFloat(),
                hasFirstItem = true,
                firstItemDecoratedTop = top
            )
        }
        // 刷新/预测布局尚未分配 adapter 位置时沿用上一帧，不把 NO_POSITION 当成远离顶部。
        if (pendingLayout) null else edgeOf(Float.POSITIVE_INFINITY)
    }.getOrNull()

    companion object {
        internal fun isFirstItemTrappedUnderPadding(
            hasFirstItem: Boolean,
            firstItemDecoratedTop: Int,
            paddingTop: Int
        ): Boolean = HostListTopAnchorGuard.isFirstItemTrappedUnderPadding(
            hasFirstItem = hasFirstItem,
            firstItemDecoratedTop = firstItemDecoratedTop,
            paddingTop = paddingTop
        )
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.top

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.ScrollView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostRecyclerAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookLog
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup

/** 只访问当前可见的分页；不能刷新 ViewPager 预加载的邻页。 */
internal class HostTopIslandPageActions(private val root: ViewGroup, private val pager: ViewGroup?) {
    private data class Content(val list: View?, val refresh: View?)
    data class State(val atTop: Boolean, val refreshing: Boolean)
    enum class Action { TOP, REFRESH, BUSY, UNAVAILABLE }
    private val appBar by lazy { findAppBar(root) }
    // 预绘制每帧在主线程调用：复用 Rect，避免每帧按节点分配临时 Rect 与集合。
    private val viewportRect = Rect()
    private val childRect = Rect()

    /** 融合带与收岛操作使用同一个当前页，避免预加载邻页的滚动位置影响顶部；热路径零分配。 */
    fun visibleList(): View? = findVisibleList(pager ?: root)

    fun state(): State {
        val content = content()
        return State(isAtTop(content), content.refresh?.let { HostTopIslandRefreshAccess.isRefreshing(it) } == true)
    }

    /** O(1) 沿可见列表向上查找其直接所属的 `SwipeRefreshLayout`，120Hz 预绘制热路径零分配。 */
    fun refreshFor(list: View?): View? {
        var ancestor = list?.parent as? View
        while (ancestor != null && ancestor !== root) {
            if (HostRecyclerAccess.isSwipeRefresh(ancestor)) return ancestor
            ancestor = ancestor.parent as? View
        }
        return null
    }

    private fun isAtTop(content: Content) =
        content.list?.canScrollVertically(-1) != true && appBar?.top?.let { it < 0 } != true

    fun click(): Action =
        runCatching {
            val content = content()
            if (content.refresh?.let { HostTopIslandRefreshAccess.isRefreshing(it) } == true) return@runCatching Action.BUSY
            if (!isAtTop(content)) {
                val list = content.list
                if (list != null) {
                    val smooth = KavaMemberLookup.inheritedMethodOrNull(list.javaClass,
                        "smoothScrollToPosition", Int::class.javaPrimitiveType!!)
                    if (smooth != null) smooth.invoke(list, 0)
                    else if (list is ScrollView) list.smoothScrollTo(0, 0)
                }
                appBar?.let {
                    KavaMemberLookup.inheritedMethodOrNull(it.javaClass, "setExpanded",
                        Boolean::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!)?.invoke(it, true, true)
                }
                ModernHookLog.info("[BIL] 顶栏灵动岛: scroll-to-top ${list?.javaClass?.name}")
                Action.TOP
            } else {
                val refresh = content.refresh
                val started = refresh?.let { it.isEnabled && HostTopIslandRefreshAccess.refresh(it) } == true
                ModernHookLog.info("[BIL] 顶栏灵动岛: refresh=$started ${refresh?.javaClass?.name}")
                if (started) Action.REFRESH else Action.UNAVAILABLE
            }
        }.onFailure { ModernHookLog.info("[BIL] 顶栏灵动岛页面操作失败: $it") }.getOrDefault(Action.UNAVAILABLE)

    private fun content(): Content {
        val list = findVisibleList(pager ?: root)
        // 找到列表后，从祖先确认刷新容器，避免其他可见控件覆盖候选。
        val refresh = refreshFor(list) ?: findVisibleRefresh(pager ?: root)
        return Content(list, refresh)
    }

    private fun findVisibleList(view: View): View? {
        if (!view.isShown) return null
        if (HostRecyclerAccess.isRecyclerView(view)) {
            // 横向轮播/频道条与 ViewPager2 内部横向列表不是纵向信息流；直接跳过避免吞掉主列表。
            return view.takeIf { HostRecyclerAccess.isVerticalRecyclerView(it) }
        }
        if (view is AbsListView || view is ScrollView) return view
        if (view !is ViewGroup) return null
        if (HostRecyclerAccess.isViewPager2(view)) {
            val strip = (if (view.childCount > 0) view.getChildAt(0) else null) as? ViewGroup ?: return null
            val page = visiblePageInStrip(view, strip) ?: return null
            return findVisibleList(page)
        }
        if (HostRecyclerAccess.isViewPager(view)) {
            val page = visiblePage(view) ?: return null
            return findVisibleList(page)
        }
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i)
            if (child.getGlobalVisibleRect(childRect)) {
                findVisibleList(child)?.let { return it }
            }
        }
        return null
    }

    private fun findVisibleRefresh(view: View): View? {
        if (!view.isShown) return null
        if (HostRecyclerAccess.isSwipeRefresh(view)) return view
        if (view !is ViewGroup) return null
        if (HostRecyclerAccess.isViewPager2(view)) {
            val strip = (if (view.childCount > 0) view.getChildAt(0) else null) as? ViewGroup ?: return null
            val page = visiblePageInStrip(view, strip) ?: return null
            return findVisibleRefresh(page)
        }
        if (HostRecyclerAccess.isViewPager(view)) {
            val page = visiblePage(view) ?: return null
            return findVisibleRefresh(page)
        }
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i)
            if (child.getGlobalVisibleRect(childRect)) {
                findVisibleRefresh(child)?.let { return it }
            }
        }
        return null
    }

    private fun visiblePageInStrip(pagerView: ViewGroup, strip: ViewGroup): View? {
        if (!pagerView.getGlobalVisibleRect(viewportRect)) return null
        var best: View? = null
        var bestArea = -1L
        for (i in 0 until strip.childCount) {
            val child = strip.getChildAt(i)
            if (!child.isShown || !child.getGlobalVisibleRect(childRect)) continue
            if (!childRect.intersect(viewportRect)) continue
            val area = childRect.width().toLong() * childRect.height()
            if (area > bestArea) {
                bestArea = area
                best = child
            }
        }
        return best
    }

    private fun visiblePage(view: ViewGroup): View? {
        if (!view.getGlobalVisibleRect(viewportRect)) return null
        val current = HostRecyclerAccess.currentItemOf(view)
        var best: View? = null
        var bestArea = -1L
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i)
            val lp = child.layoutParams
            if (HostRecyclerAccess.isDecorLayoutParams(lp)) continue
            if (!child.isShown || !child.getGlobalVisibleRect(childRect)) continue
            if (current != null && HostRecyclerAccess.layoutParamsPosition(lp) == current) {
                return child
            }
            if (!childRect.intersect(viewportRect)) continue
            val area = childRect.width().toLong() * childRect.height()
            if (area > bestArea) {
                bestArea = area
                best = child
            }
        }
        return best
    }

    private fun findAppBar(view: View): View? {
        if (HostRecyclerAccess.isAppBarLayout(view)) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            findAppBar(view.getChildAt(i))?.let { return it }
        }
        return null
    }
}

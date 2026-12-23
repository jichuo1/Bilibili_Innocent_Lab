// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.view.View
import android.view.ViewGroup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * 宿主列表、翻页器与下拉刷新控件的共享类型识别与缓存反射入口。
 *
 * 统一供经典首页（`top/`）与 khome Compose 首页（`chrome/`）复用，避免跨包反向依赖与
 * 120Hz 预绘制热路径反复分配 `KavaMemberLookup` 键对象或遍历继承链。
 * 所有反射元数据经 [BoundedClassCache.forReflection] 弱键软值缓存并接入内存压力裁剪。
 */
internal object HostRecyclerAccess {
    private const val MAX_INHERITANCE_DEPTH = 24

    private const val FLAG_RECYCLER_VIEW = 1 shl 0
    private const val FLAG_SWIPE_REFRESH = 1 shl 1
    private const val FLAG_VIEW_PAGER = 1 shl 2
    private const val FLAG_VIEW_PAGER2 = 1 shl 3
    private const val FLAG_APP_BAR = 1 shl 4
    private const val FLAG_COORDINATOR = 1 shl 5
    private const val FLAG_SCROLLING_BEHAVIOR = 1 shl 6
    private const val FLAG_VIEW_PAGER_ANY = 1 shl 7
    private const val FLAG_VIEW_PAGER2_ANY = 1 shl 8

    internal class RecyclerMethods(
        val getLayoutManager: Method?,
        val getScrollState: Method?,
        val scrollToPosition: Method?
    )

    internal class LayoutManagerMethods(
        val canScrollVertically: Method?,
        val scrollToPositionWithOffset: Method?,
        val getPosition: Method?,
        val getDecoratedTop: Method?,
        val getDecoratedMeasuredHeight: Method?
    )

    internal class PagerMethods(
        val getCurrentItem: Method?
    )

    internal class LayoutParamsAccess(
        val isDecor: Field?,
        val position: Field?,
        val getBehavior: Method?
    )

    internal class SwipeRefreshMethods(
        val getStart: Method?,
        val getEnd: Method?,
        val setProgressViewOffset: Method?,
        val isRefreshing: Method?
    )

    private val viewTypes = BoundedClassCache<Int>(
        maxEntries = 128,
        tag = "host.ui.view_types"
    )
    private val recyclerMethods = BoundedClassCache.forReflection<RecyclerMethods>(
        maxEntries = 64,
        tag = "host.ui.recycler_methods"
    )
    private val layoutManagerMethods = BoundedClassCache.forReflection<LayoutManagerMethods>(
        maxEntries = 64,
        tag = "host.ui.lm_methods"
    )
    private val pagerMethods = BoundedClassCache.forReflection<PagerMethods>(
        maxEntries = 32,
        tag = "host.ui.pager_methods"
    )
    private val layoutParamsAccess = BoundedClassCache.forReflection<LayoutParamsAccess>(
        maxEntries = 64,
        tag = "host.ui.lp_access"
    )
    private val swipeRefreshMethods = BoundedClassCache.forReflection<SwipeRefreshMethods>(
        maxEntries = 32,
        tag = "host.ui.swipe_refresh_methods"
    )

    private fun typeMask(clazz: Class<*>): Int = viewTypes.getOrPut(clazz) { type ->
        var mask = 0
        var current: Class<*>? = type
        var remaining = MAX_INHERITANCE_DEPTH
        while (current != null && remaining-- > 0) {
            val fullName = current.name
            val simple = current.simpleName
            if (fullName == HostRecyclerTypes.RECYCLER_VIEW || simple == "RecyclerView") {
                mask = mask or FLAG_RECYCLER_VIEW
            }
            if (simple == "SwipeRefreshLayout" || simple.contains("SwipeRefreshLayout")) {
                mask = mask or FLAG_SWIPE_REFRESH
            }
            if (simple == "ViewPager") mask = mask or FLAG_VIEW_PAGER
            if (simple == "ViewPager2") mask = mask or FLAG_VIEW_PAGER2
            if (simple == "AppBarLayout") mask = mask or FLAG_APP_BAR
            if (simple == "CoordinatorLayout") mask = mask or FLAG_COORDINATOR
            if (simple == "ScrollingViewBehavior") mask = mask or FLAG_SCROLLING_BEHAVIOR
            if (simple.contains("ViewPager")) mask = mask or FLAG_VIEW_PAGER_ANY
            if (simple.contains("ViewPager2")) mask = mask or FLAG_VIEW_PAGER2_ANY
            current = current.superclass
        }
        mask
    }

    fun isRecyclerView(view: View): Boolean = (typeMask(view.javaClass) and FLAG_RECYCLER_VIEW) != 0

    fun isSwipeRefresh(view: View): Boolean = (typeMask(view.javaClass) and FLAG_SWIPE_REFRESH) != 0

    fun isViewPager(view: View): Boolean = (typeMask(view.javaClass) and FLAG_VIEW_PAGER) != 0

    fun isViewPager2(view: View): Boolean = (typeMask(view.javaClass) and FLAG_VIEW_PAGER2) != 0

    fun isViewPagerLike(view: View): Boolean = (typeMask(view.javaClass) and FLAG_VIEW_PAGER_ANY) != 0

    fun isViewPager2Like(view: View): Boolean = (typeMask(view.javaClass) and FLAG_VIEW_PAGER2_ANY) != 0

    fun isAppBarLayout(view: View): Boolean = (typeMask(view.javaClass) and FLAG_APP_BAR) != 0

    fun isCoordinatorLayout(view: View): Boolean = (typeMask(view.javaClass) and FLAG_COORDINATOR) != 0

    fun isScrollingViewBehavior(behavior: Any): Boolean = (typeMask(behavior.javaClass) and FLAG_SCROLLING_BEHAVIOR) != 0

    fun recyclerMethodsOf(clazz: Class<*>): RecyclerMethods = recyclerMethods.getOrPut(clazz) { type ->
        RecyclerMethods(
            getLayoutManager = KavaMemberLookup.inheritedMethodOrNull(type, "getLayoutManager"),
            getScrollState = KavaMemberLookup.inheritedMethodOrNull(type, "getScrollState"),
            scrollToPosition = KavaMemberLookup.inheritedMethodOrNull(type, "scrollToPosition", Int::class.javaPrimitiveType!!)
        )
    }

    fun layoutManagerMethodsOf(clazz: Class<*>): LayoutManagerMethods = layoutManagerMethods.getOrPut(clazz) { type ->
        val intType = Int::class.javaPrimitiveType!!
        LayoutManagerMethods(
            canScrollVertically = KavaMemberLookup.inheritedMethodOrNull(type, "canScrollVertically"),
            scrollToPositionWithOffset = KavaMemberLookup.inheritedMethodOrNull(type, "scrollToPositionWithOffset", intType, intType),
            getPosition = KavaMemberLookup.inheritedMethodOrNull(type, "getPosition", View::class.java),
            getDecoratedTop = KavaMemberLookup.inheritedMethodOrNull(type, "getDecoratedTop", View::class.java),
            getDecoratedMeasuredHeight = KavaMemberLookup.inheritedMethodOrNull(type, "getDecoratedMeasuredHeight", View::class.java)
        )
    }

    private fun pagerMethodsOf(clazz: Class<*>): PagerMethods = pagerMethods.getOrPut(clazz) { type ->
        PagerMethods(
            getCurrentItem = KavaMemberLookup.inheritedMethodOrNull(type, "getCurrentItem")
        )
    }

    private fun layoutParamsAccessOf(clazz: Class<*>): LayoutParamsAccess = layoutParamsAccess.getOrPut(clazz) { type ->
        LayoutParamsAccess(
            isDecor = KavaMemberLookup.fieldOrNull(type, "isDecor", includeSuperclasses = true),
            position = KavaMemberLookup.fieldOrNull(type, "position", includeSuperclasses = true),
            getBehavior = KavaMemberLookup.inheritedMethodOrNull(type, "getBehavior")
        )
    }

    fun swipeRefreshMethodsOf(clazz: Class<*>): SwipeRefreshMethods = swipeRefreshMethods.getOrPut(clazz) { type ->
        val boolType = Boolean::class.javaPrimitiveType!!
        val intType = Int::class.javaPrimitiveType!!
        SwipeRefreshMethods(
            getStart = KavaMemberLookup.inheritedMethodOrNull(type, "getProgressViewStartOffset"),
            getEnd = KavaMemberLookup.inheritedMethodOrNull(type, "getProgressViewEndOffset"),
            setProgressViewOffset = KavaMemberLookup.inheritedMethodOrNull(type, "setProgressViewOffset", boolType, intType, intType),
            isRefreshing = KavaMemberLookup.inheritedMethodOrNull(type, "isRefreshing")
        )
    }

    fun layoutManagerOf(view: View): Any? {
        val method = recyclerMethodsOf(view.javaClass).getLayoutManager ?: return null
        return try {
            method.invoke(view)
        } catch (_: Throwable) {
            null
        }
    }

    fun isVerticalRecyclerView(view: View): Boolean {
        if (!isRecyclerView(view)) return false
        val manager = layoutManagerOf(view) ?: return false
        val canScroll = layoutManagerMethodsOf(manager.javaClass).canScrollVertically ?: return false
        return try {
            canScroll.invoke(manager) == true
        } catch (_: Throwable) {
            false
        }
    }

    fun scrollStateOf(view: View): Int {
        val method = recyclerMethodsOf(view.javaClass).getScrollState ?: return 0
        return try {
            method.invoke(view) as? Int ?: 0
        } catch (_: Throwable) {
            0
        }
    }

    /**
     * 将纵向列表锚定回首项起点（`decoratedTop == paddingTop`）。
     * 优先走 `LayoutManager.scrollToPositionWithOffset(0, 0)`（覆盖 Linear/Grid/StaggeredGrid），
     * 规避 `paddingTop` 增大时 `spaceChange < 0` 导致 `scrollToPosition(0)` 保留旧 5dp 坐标；
     * 缺失该签名时退回 `RecyclerView.scrollToPosition(0)`。
     */
    fun anchorToTop(view: View) {
        try {
            val manager = layoutManagerOf(view)
            val withOffset = manager?.let { layoutManagerMethodsOf(it.javaClass).scrollToPositionWithOffset }
            if (withOffset != null) {
                withOffset.invoke(manager, 0, 0)
                return
            }
            recyclerMethodsOf(view.javaClass).scrollToPosition?.invoke(view, 0)
        } catch (_: Throwable) {
            // 故障开放：宿主自定义 LayoutManager 或异常状态不得向主线程逃逸。
        }
    }

    fun currentItemOf(pager: ViewGroup): Int? {
        val method = pagerMethodsOf(pager.javaClass).getCurrentItem ?: return null
        return try {
            method.invoke(pager) as? Int
        } catch (_: Throwable) {
            null
        }
    }

    fun isDecorLayoutParams(lp: ViewGroup.LayoutParams?): Boolean {
        if (lp == null) return false
        val field = layoutParamsAccessOf(lp.javaClass).isDecor ?: return false
        return try {
            field.get(lp) == true
        } catch (_: Throwable) {
            false
        }
    }

    fun layoutParamsPosition(lp: ViewGroup.LayoutParams?): Any? {
        if (lp == null) return null
        val field = layoutParamsAccessOf(lp.javaClass).position ?: return null
        return try {
            field.get(lp)
        } catch (_: Throwable) {
            null
        }
    }

    fun behaviorOf(view: View): Any? {
        val lp = view.layoutParams ?: return null
        val method = layoutParamsAccessOf(lp.javaClass).getBehavior ?: return null
        return try {
            method.invoke(lp)
        } catch (_: Throwable) {
            null
        }
    }

    fun isRefreshing(view: View, defaultOnError: Boolean = false): Boolean {
        val method = swipeRefreshMethodsOf(view.javaClass).isRefreshing ?: return defaultOnError
        return try {
            method.invoke(view) == true
        } catch (_: Throwable) {
            defaultOnError
        }
    }

    internal const val NO_PROGRESS_OFFSETS: Long = Long.MIN_VALUE

    fun packProgressOffsets(start: Int, end: Int): Long =
        (start.toLong() shl 32) or (end.toLong() and 0xFFFFFFFFL)

    fun unpackProgressStart(packed: Long): Int = (packed shr 32).toInt()

    fun unpackProgressEnd(packed: Long): Int = packed.toInt()

    /** 读取下拉刷新当前的 `(start, end)` 像素偏移（零分配打包）；缺失 getter 或调用异常返回 [NO_PROGRESS_OFFSETS]。 */
    fun readProgressViewOffsetsPacked(view: View): Long {
        val methods = swipeRefreshMethodsOf(view.javaClass)
        val getStart = methods.getStart ?: return NO_PROGRESS_OFFSETS
        val getEnd = methods.getEnd ?: return NO_PROGRESS_OFFSETS
        return try {
            val start = getStart.invoke(view) as? Int ?: return NO_PROGRESS_OFFSETS
            val end = getEnd.invoke(view) as? Int ?: return NO_PROGRESS_OFFSETS
            packProgressOffsets(start, end)
        } catch (_: Throwable) {
            NO_PROGRESS_OFFSETS
        }
    }

    /** 仅在下拉刷新未进行时调整进度球偏移，避免打断正在旋转的原生刷新动画。 */
    fun setProgressViewOffsetIfIdle(view: View, scale: Boolean, start: Int, end: Int): Boolean {
        val methods = swipeRefreshMethodsOf(view.javaClass)
        val setter = methods.setProgressViewOffset ?: return false
        return try {
            if (methods.isRefreshing?.invoke(view) == true) return false
            setter.invoke(view, scale, start, end)
            true
        } catch (_: Throwable) {
            false
        }
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.top

import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.HostComposeTopTabCentering
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.HostKhomeFloatPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.HostKhomeTopFloat
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostListTopAnchorGuard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostPreDrawCancelGuard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostRecyclerAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostSwipeRefreshGuard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostSwipeRefreshOffsetPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostSwipeRefreshOffsetTracker
import org.junit.Assert.*
import org.junit.Test

class HostTopChromePoliciesTest {
    private class StubOffsetLayoutManager {
        var calls = 0
        var lastPosition = -1
        var lastOffset = -1

        @Suppress("unused")
        fun scrollToPositionWithOffset(pos: Int, offset: Int) {
            calls++
            lastPosition = pos
            lastOffset = offset
        }
    }

    private class StubAnchorRecyclerView : android.view.View(null) {
        var manager: Any? = null
        var throwOnGetManager: Boolean = false
        var fallbackCalls = 0
        var lastFallbackPosition = -1

        @Suppress("unused")
        fun getLayoutManager(): Any? {
            if (throwOnGetManager) error("simulated host layout manager failure")
            return manager
        }

        @Suppress("unused")
        fun scrollToPosition(pos: Int) {
            fallbackCalls++
            lastFallbackPosition = pos
        }
    }

    private class StubDynamicLayoutManager(private val reportedTop: Int) {
        @Suppress("unused")
        fun getPosition(child: android.view.View): Int = 0

        @Suppress("unused")
        fun getDecoratedTop(child: android.view.View): Int = reportedTop

        @Suppress("unused")
        fun getDecoratedMeasuredHeight(child: android.view.View): Int = 420
    }

    private class StubDynamicRecyclerView : android.view.ViewGroup(null) {
        var manager: Any? = null
        var stubChild: android.view.View? = null
        var stubPaddingTop: Int = 0
        var stubCanScrollUp: Boolean = false

        @Suppress("unused")
        fun getLayoutManager(): Any? = manager

        override fun getChildCount(): Int = if (stubChild != null) 1 else 0
        override fun getChildAt(index: Int): android.view.View = stubChild!!
        override fun getPaddingTop(): Int = stubPaddingTop
        override fun canScrollVertically(direction: Int): Boolean = direction < 0 && stubCanScrollUp
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
    }

    private class StubSwipeRefreshView : android.view.View(null) {
        var refreshingState: Boolean = false
        var setOffsetCalls: Int = 0
        var lastScale: Boolean = true
        var lastStart: Int = -1
        var lastEnd: Int = -1

        @Suppress("unused")
        fun isRefreshing(): Boolean = refreshingState

        @Suppress("unused")
        fun setProgressViewOffset(scale: Boolean, start: Int, end: Int) {
            setOffsetCalls++
            lastScale = scale
            lastStart = start
            lastEnd = end
        }
    }

    private class StubReadableSwipeRefreshView : android.view.View(null) {
        var refreshingState: Boolean = false
        var startOffset: Int = -183
        var endOffset: Int = 209
        var setOffsetCalls: Int = 0
        var lastScale: Boolean = true

        @Suppress("unused")
        fun isRefreshing(): Boolean = refreshingState

        @Suppress("unused")
        fun getProgressViewStartOffset(): Int = startOffset

        @Suppress("unused")
        fun getProgressViewEndOffset(): Int = endOffset

        @Suppress("unused")
        fun setProgressViewOffset(scale: Boolean, start: Int, end: Int) {
            setOffsetCalls++
            lastScale = scale
            startOffset = start
            endOffset = end
        }
    }

    private fun <T : Any> allocateStub(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        @Suppress("UNCHECKED_CAST")
        return unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(theUnsafe, clazz) as T
    }

    private fun allocateStubRecyclerView(): StubAnchorRecyclerView = allocateStub(StubAnchorRecyclerView::class.java)

    private fun plan(
        count: Int = 2,
        dock: Int = 600,
        left: Int = 0,
        right: Int = 540,
        paddingLeft: Int = 0,
        paddingRight: Int = 0,
        stripLeft: Int = 0,
        stripRight: Int = 0,
        marginLeft: Int = 0,
        marginRight: Int = 0,
        occupied: Int = 160
    ) = HostTopTabCenteringPolicy.plan(
        count, dock, 0, 0, left, right, paddingLeft, paddingRight,
        stripLeft, stripRight, marginLeft, marginRight, occupied
    )

    @Test
    fun verifyCapsuleWidthTabCenteringAndFadePolicies() {
        // HostTopCapsuleWidthPolicy: phone widths keep their margin
        run {
            assertEquals(16f, HostTopCapsuleWidthPolicy.marginDp(393f, 16f, 0f), 0f)
            assertEquals(16f, HostTopCapsuleWidthPolicy.marginDp(599f, 16f, 0f), 0f)
            assertEquals(0f, HostTopCapsuleWidthPolicy.marginDp(393f, 0f, 0f), 0f)
        }

        // HostTopCapsuleWidthPolicy: wide windows cap and center the capsule
        run {
            val margin = HostTopCapsuleWidthPolicy.marginDp(1280f, 16f, 0f)
            assertEquals(HostTopCapsuleWidthPolicy.MAX_WIDTH_DP, 1280f - margin * 2f, 0.001f)
            assertEquals(20f, HostTopCapsuleWidthPolicy.marginDp(600f, 16f, 0f), 0f)
        }

        // HostTopCapsuleWidthPolicy: cutouts and side navigation widen the margin
        run {
            assertEquals((800f - 560f) / 2f, HostTopCapsuleWidthPolicy.marginDp(800f, 16f, 48f), 0f)
            assertEquals(200f + 4f, HostTopCapsuleWidthPolicy.marginDp(800f, 16f, 200f), 0f)
            assertEquals(30f + 4f, HostTopCapsuleWidthPolicy.marginDp(393f, 16f, 30f), 0f)
            assertEquals(24f + 4f, HostTopCapsuleWidthPolicy.marginDp(393f, 0f, 24f), 0f)
        }

        // HostTopCapsuleWidthPolicy: top capsule stays wider than largest capped bottom bar
        assertTrue(HostTopCapsuleWidthPolicy.MAX_WIDTH_DP > 5 * 96f + 8f)

        // HostTopTabCenteringPolicy: one or two tabs center on full capsule while keeping right action viewport
        for (count in 1..2) {
            val result = requireNotNull(plan(count))
            assertEquals(HostTopTabCenteringPolicy.Plan(60, 0, 480), result)
            assertEquals(300, result.leftPadding + result.stripWidth / 2)
            assertEquals(540, result.leftPadding + result.stripWidth)
        }

        // HostTopTabCenteringPolicy: larger tab counts and empty models restore native layout
        for (count in listOf(0, 3, 4, 12)) assertNull(plan(count))
        assertNull(plan(occupied = 0))

        // HostTopTabCenteringPolicy: measured action width is not assumed fixed dp
        assertEquals(HostTopTabCenteringPolicy.Plan(96, 0, 408), plan(right = 504))
        assertEquals(HostTopTabCenteringPolicy.Plan(24, 0, 552), plan(right = 576))
        assertEquals(HostTopTabCenteringPolicy.Plan(0, 70, 460), plan(left = 70, right = 600))

        // HostTopTabCenteringPolicy: existing viewport insets and strip padding stay outside occupied label region
        run {
            val result = requireNotNull(
                plan(left = 20, right = 540, paddingLeft = 8, paddingRight = 12, stripLeft = 18, stripRight = 6, marginLeft = 4, marginRight = 10)
            )
            val stripStart = 20 + result.leftPadding + 4
            val labelCenter = stripStart + 18 + (result.stripWidth - 18 - 6) / 2
            assertEquals(300, labelCenter)
            assertTrue(result.leftPadding >= 8)
            assertTrue(result.rightPadding >= 12)
            assertTrue(stripStart + result.stripWidth + 10 <= 540 - 12)
        }

        // HostTopTabCenteringPolicy: wide labels or viewport entirely on one side do not overlap actions
        assertNull(plan(occupied = 481))
        assertNull(plan(right = 260))
        assertNull(plan(left = 340, right = 600))

        // HostTopTabCenteringPolicy: odd capsule dimensions center within half pixel without drift
        run {
            val result = requireNotNull(plan(dock = 601, right = 541))
            assertEquals(300.5f, result.leftPadding + result.stripWidth / 2f, 0f)
            assertEquals(result, plan(dock = 601, right = 541))
        }

        // HostTopTabCenteringPolicy: invalid or out of capsule bounds are rejected
        assertNull(plan(left = -1))
        assertNull(plan(right = 601))
        assertNull(plan(paddingLeft = -1))
        assertNull(plan(left = 540, right = 540))

        // HostTopTabCenteringPolicy: Compose placement shares full capsule center and fit protection
        assertEquals(220, HostTopTabCenteringPolicy.centeredOffset(2, 600, 0, 540, 160))
        assertEquals(200, HostTopTabCenteringPolicy.centeredOffset(2, 600, 20, 540, 160))
        assertNull(HostTopTabCenteringPolicy.centeredOffset(3, 600, 0, 540, 160))
        assertNull(HostTopTabCenteringPolicy.centeredOffset(2, 600, 0, 540, 481))

        // HostTopTabCenteringPolicy: tabs stay put while collapsing AppBar grows actions padding frame by frame
        run {
            val density = 2.75f
            val dock = (411 * density).toInt()
            val expanded = dock - (54 * density).toInt()
            val content = (48 * density).toInt()
            val positions = (0..38).map { step ->
                val viewport = dock - ((54 + step) * density).toInt()
                HostTopTabCenteringPolicy.dockCenteredOffset(1, dock, 0, 0, expanded, viewport, content)
            }
            assertTrue(positions.all { it != null })
            assertEquals("One fixed position through the whole collapse", 1, positions.toSet().size)
            assertEquals(dock / 2f, positions.first()!! + content / 2f, 1f)
            val collapsedEdge = dock - (92 * density).toInt()
            assertEquals(
                positions.first(),
                HostTopTabCenteringPolicy.dockCenteredOffset(1, dock, 0, 0, collapsedEdge, expanded, content)
            )
        }

        // HostTopTabCenteringPolicy: dock centering declines what native layout must keep
        assertNull("Three tabs", HostTopTabCenteringPolicy.dockCenteredOffset(3, 1000, 0, 0, 900, 800, 100))
        assertNull("Centered tabs would reach the actions", HostTopTabCenteringPolicy.dockCenteredOffset(2, 1000, 0, 0, 900, 560, 200))
        assertNull("Viewport outside the capsule", HostTopTabCenteringPolicy.dockCenteredOffset(1, 1000, 100, 100, 1000, 950, 100))
        assertNull("Unmeasured viewport", HostTopTabCenteringPolicy.dockCenteredOffset(1, 1000, 0, 0, 900, 0, 100))
        assertEquals("Viewport offset inside the capsule is local", 400, HostTopTabCenteringPolicy.dockCenteredOffset(1, 1000, 50, 50, 900, 850, 100))

        // HostTopTabFadePolicy
        assertEquals(10, HostTopTabFadePolicy.endPadding(10, 900, 920))
        assertEquals(10 + 60, HostTopTabFadePolicy.endPadding(10, 980, 920))
        assertEquals(60, HostTopTabFadePolicy.endPadding(-4, 980, 920))
        assertEquals(1000 - (700 - 10 - 90), HostTopTabFadePolicy.maxScroll(1000, 700, 10, 90))
        assertEquals(0, HostTopTabFadePolicy.maxScroll(500, 700, 0, 90))
        assertEquals(0f, HostTopTabFadePolicy.leadingStrength(0, 48f), 0f)
        assertEquals(.5f, HostTopTabFadePolicy.leadingStrength(24, 48f), 0f)
        assertEquals(1f, HostTopTabFadePolicy.leadingStrength(400, 48f), 0f)
        assertEquals(1f, HostTopTabFadePolicy.trailingStrength(0, 300, 48f), 0f)
        assertEquals(.25f, HostTopTabFadePolicy.trailingStrength(288, 300, 48f), 0f)
        assertEquals(0f, HostTopTabFadePolicy.trailingStrength(300, 300, 48f), 0f)
        assertEquals(0f, HostTopTabFadePolicy.trailingStrength(0, 0, 48f), 0f)
        run {
            val end = 900f
            val radius = 60f
            assertEquals(end, HostTopTabArcShape.trailingBoundary(end, radius, 0f), 0f)
            assertEquals(end - radius + 48f, HostTopTabArcShape.trailingBoundary(end, radius, 36f), 0.001f)
            assertEquals(HostTopTabArcShape.trailingBoundary(end, radius, 36f), HostTopTabArcShape.trailingBoundary(end, radius, -36f), 0f)
            assertEquals(end - radius, HostTopTabArcShape.trailingBoundary(end, radius, 60f), 0f)
            assertEquals(end - radius, HostTopTabArcShape.trailingBoundary(end, radius, 90f), 0f)
            for (dy in listOf(-70f, -30f, 0f, 12f, 59f)) {
                val trailing = HostTopTabArcShape.trailingBoundary(500f, 40f, dy)
                assertEquals(500f - (trailing - 500f), HostTopTabArcShape.leadingBoundary(500f, 40f, dy), 0.001f)
            }
            assertEquals(500f, HostTopTabArcShape.trailingBoundary(500f, 0f, 20f), 0f)
            assertEquals(0f, HostTopTabFadePolicy.leadingStrength(10, 0f), 0f)
            assertEquals(0f, HostTopTabFadePolicy.trailingStrength(0, 10, 0f), 0f)
        }

        // Compose RTL fade direction and right-anchored centering
        run {
            val ltr = HostComposeTopTabCentering.resolveFadeLayout(
                tabLeft = 0, tabWidth = 800, safeLeft = 0, safeRight = 760,
                scrollValue = 0, scrollMax = 300, density = 2f, fontScale = 1f, isRtl = false
            )
            assertEquals(0f, ltr.start, 0f)
            assertEquals(760f - HostTopTabFadePolicy.ACTION_GAP_DP * 2f, ltr.end, 0.01f)
            assertEquals(0f, ltr.leading, 0f)
            assertEquals(1f, ltr.trailing, 0f)

            val rtl = HostComposeTopTabCentering.resolveFadeLayout(
                tabLeft = 0, tabWidth = 800, safeLeft = 120, safeRight = 800,
                scrollValue = 0, scrollMax = 300, density = 2f, fontScale = 1.25f, isRtl = true
            )
            assertEquals(120f + HostTopTabFadePolicy.ACTION_GAP_DP * 2f * 1.25f, rtl.start, 0.01f)
            assertEquals(800f, rtl.end, 0.01f)
            assertEquals(1f, rtl.leading, 0f)
            assertEquals(0f, rtl.trailing, 0f)

            val localX = HostComposeTopTabCentering.resolveCenteredOffset(
                count = 2, dockWidth = 1000, tabLeft = 100, tabWidth = 900,
                safeLeft = 100, safeRight = 1000, viewportWidth = 800, contentWidth = 200, isRtl = true
            )
            assertEquals(200, localX)
        }
    }

    @Test
    fun verifyTopBarInsetsFusionFadeAndKhomeChurnPolicies() {
        // topBarStatusInsetTrustsNonNullInsetsZeroAndUsesDisplayCutoutMax
        assertEquals(
            0,
            HostTopBarFxController.selectStatusBarInset(
                hasInsets = true, statusBarTop = 0, displayCutoutTop = 0,
                legacySystemWindowInsetTop = 0, resourceStatusBarHeight = 96, density = 3f, isAtLeastApi30 = true
            )
        )
        assertEquals(
            128,
            HostTopBarFxController.selectStatusBarInset(
                hasInsets = true, statusBarTop = 72, displayCutoutTop = 128,
                legacySystemWindowInsetTop = 72, resourceStatusBarHeight = 96, density = 3f, isAtLeastApi30 = true
            )
        )
        assertEquals(
            96,
            HostTopBarFxController.selectStatusBarInset(
                hasInsets = false, statusBarTop = 0, displayCutoutTop = 0, resourceStatusBarHeight = 96, density = 3f
            )
        )
        assertEquals(
            72,
            HostTopBarFxController.selectStatusBarInset(
                hasInsets = false, statusBarTop = 0, displayCutoutTop = 0, resourceStatusBarHeight = 0, density = 3f
            )
        )
        // 冷启动开屏暂时隐藏状态栏时，ignoringVisibilityStatusBarTop 仍给出全屏窗口真实状态栏高度，避免融合带静默失活。
        assertEquals(
            84,
            HostTopBarFxController.selectStatusBarInset(
                hasInsets = true, statusBarTop = 0, displayCutoutTop = 0,
                legacySystemWindowInsetTop = 0, resourceStatusBarHeight = 96, density = 3f,
                isAtLeastApi30 = true, ignoringVisibilityStatusBarTop = 84
            )
        )
        assertEquals(
            72,
            HostTopBarFxController.selectStatusBarInset(
                hasInsets = true, statusBarTop = 0, displayCutoutTop = 0,
                legacySystemWindowInsetTop = 64, resourceStatusBarHeight = 96, density = 3f,
                isAtLeastApi30 = false, ignoringVisibilityStatusBarTop = 72
            )
        )

        // 首项被困在胶囊内边距之下（如 9.21+ WindowPaneStyleComponent 覆写 5dp 布局后恢复 56dp padding）必须被识别。
        assertTrue(HostTopListPosition.isFirstItemTrappedUnderPadding(hasFirstItem = true, firstItemDecoratedTop = 15, paddingTop = 168))
        assertTrue(HostTopListPosition.isFirstItemTrappedUnderPadding(hasFirstItem = true, firstItemDecoratedTop = 0, paddingTop = 168))
        assertFalse(HostTopListPosition.isFirstItemTrappedUnderPadding(hasFirstItem = true, firstItemDecoratedTop = 168, paddingTop = 168))
        assertFalse(HostTopListPosition.isFirstItemTrappedUnderPadding(hasFirstItem = true, firstItemDecoratedTop = 176, paddingTop = 168))
        assertFalse(HostTopListPosition.isFirstItemTrappedUnderPadding(hasFirstItem = true, firstItemDecoratedTop = -24, paddingTop = 168))
        assertFalse(HostTopListPosition.isFirstItemTrappedUnderPadding(hasFirstItem = false, firstItemDecoratedTop = 15, paddingTop = 168))
        assertFalse(HostTopListPosition.isFirstItemTrappedUnderPadding(hasFirstItem = true, firstItemDecoratedTop = 15, paddingTop = 0))

        // anchorRecyclerToTop 优先调用 LayoutManager.scrollToPositionWithOffset(0, 0)，缺失时回退 scrollToPosition(0)，异常时故障开放。
        run {
            val lmWithOffset = StubOffsetLayoutManager()
            val rvWithOffset = allocateStubRecyclerView().apply {
                manager = lmWithOffset
            }
            HostTopBarFxController.anchorRecyclerToTop(rvWithOffset)
            assertEquals(1, lmWithOffset.calls)
            assertEquals(0, lmWithOffset.lastPosition)
            assertEquals(0, lmWithOffset.lastOffset)
            assertEquals(0, rvWithOffset.fallbackCalls)

            val rvFallbackOnly = allocateStubRecyclerView().apply {
                manager = Any()
                lastFallbackPosition = -1
            }
            HostTopBarFxController.anchorRecyclerToTop(rvFallbackOnly)
            assertEquals(1, rvFallbackOnly.fallbackCalls)
            assertEquals(0, rvFallbackOnly.lastFallbackPosition)

            val rvThrowing = allocateStubRecyclerView().apply {
                throwOnGetManager = true
            }
            HostTopBarFxController.anchorRecyclerToTop(rvThrowing)
        }

        // HostTopListPosition 在宿主动态替换 LayoutManager 后必须立即读取新实例，不得粘滞未 GC 的旧实例。
        run {
            val child = allocateStubRecyclerView()
            val lmOld = StubDynamicLayoutManager(reportedTop = 15)
            val lmNew = StubDynamicLayoutManager(reportedTop = 168)
            val rv = allocateStub(StubDynamicRecyclerView::class.java).apply {
                stubChild = child
                stubPaddingTop = 168
                stubCanScrollUp = false
                manager = lmOld
            }
            val pos = HostTopListPosition(rv)
            val beforeSwap = pos.edge()!!
            assertTrue(beforeSwap.hasFirstItem)
            assertEquals(15, beforeSwap.firstItemDecoratedTop)

            rv.manager = lmNew
            val afterSwap = pos.edge()!!
            assertTrue(afterSwap.hasFirstItem)
            assertEquals(168, afterSwap.firstItemDecoratedTop)
            // 保持 lmOld 强引用，确保上述断言不依赖 GC。
            assertNotSame(lmOld, lmNew)
        }

        // HostRecyclerAccess.setProgressViewOffsetIfIdle 在下拉刷新进行中不得打断原生转圈动画。
        run {
            val refresh = allocateStub(StubSwipeRefreshView::class.java).apply {
                refreshingState = true
                lastScale = true
                lastStart = -1
                lastEnd = -1
            }
            assertFalse(HostRecyclerAccess.setProgressViewOffsetIfIdle(refresh, false, 168, 288))
            assertEquals(0, refresh.setOffsetCalls)

            refresh.refreshingState = false
            assertTrue(HostRecyclerAccess.setProgressViewOffsetIfIdle(refresh, false, 168, 288))
            assertEquals(1, refresh.setOffsetCalls)
            assertFalse(refresh.lastScale)
            assertEquals(168, refresh.lastStart)
            assertEquals(288, refresh.lastEnd)
        }

        // 全版本下拉刷新（标准 40dp + 装扮 56dp）：偏移整体下移避开悬浮顶栏，保持 1.0x 原生行程，
        // 并在 .garb.LOAD_EQUIP_CHANGE 仅覆写 mOriginalOffsetTop 时不发生二次下移。
        run {
            // 复现 8.90.2 density≈3.268、装扮 56dp（-183, 209）与悬浮顶栏 56dp（183px）场景。
            val refresh = allocateStub(StubReadableSwipeRefreshView::class.java).apply {
                startOffset = -183
                endOffset = 209
                refreshingState = false
            }
            assertTrue(HostTopBarFxController.alignSwipeRefresh(refresh, topPadding = 183, density = 3.268f, nowMs = 100L))
            assertEquals(1, refresh.setOffsetCalls)
            assertEquals(0, refresh.startOffset)
            assertEquals(209, refresh.endOffset) // 64dp，距 50dp 悬浮胶囊底边净空 14dp；行程 209-0=209（64dp）
            // 已对齐时幂等，不重复写入。
            assertTrue(HostTopBarFxController.alignSwipeRefresh(refresh, topPadding = 183, density = 3.268f, nowMs = 400L))
            assertEquals(1, refresh.setOffsetCalls)

            // 模拟 Bilibili SwipeRefreshLayout.v/u/i(Z) 切换为标准 40dp（仅重置 mOriginalOffsetTop = -131，不改 end=209）。
            refresh.startOffset = -131
            assertTrue(HostTopBarFxController.alignSwipeRefresh(refresh, topPadding = 183, density = 3.268f, nowMs = 700L))
            assertEquals(2, refresh.setOffsetCalls)
            assertEquals(52, refresh.startOffset)
            assertEquals(261, refresh.endOffset) // 80dp，行程 261-52=209（64dp）

            // 再次模拟装扮重载回 56dp（仅覆写 mOriginalOffsetTop = -183，end 仍停留在上次写入的 261）：
            // 必须按原基准 end=209 还原为 (0, 209)，严禁把 261 当新基准再次下移！
            refresh.startOffset = -183
            assertTrue(HostTopBarFxController.alignSwipeRefresh(refresh, topPadding = 183, density = 3.268f, nowMs = 1000L))
            assertEquals(3, refresh.setOffsetCalls)
            assertEquals(0, refresh.startOffset)
            assertEquals(209, refresh.endOffset)

            // 下拉刷新进行中即使发生漂移也不得打断转圈；刷新结束后立刻补齐。
            refresh.startOffset = -183
            refresh.refreshingState = true
            assertFalse(HostTopBarFxController.alignSwipeRefresh(refresh, topPadding = 183, density = 3.268f, nowMs = 1300L))
            assertEquals(3, refresh.setOffsetCalls)
            refresh.refreshingState = false
            assertTrue(HostTopBarFxController.alignSwipeRefresh(refresh, topPadding = 183, density = 3.268f, nowMs = 1600L))
            assertEquals(4, refresh.setOffsetCalls)
            assertEquals(0, refresh.startOffset)
            assertEquals(209, refresh.endOffset)
        }

        // HostSwipeRefreshGuard：滚离顶部零调用、停顶 250ms 节流检测漂移、刷新中 50ms 延后重试、切页立即生效。
        run {
            var now = 1000L
            var alignCalls = 0
            var alignResult = true
            val guard = HostSwipeRefreshGuard(clock = { now })
            val refreshA = allocateStub(StubReadableSwipeRefreshView::class.java)
            val refreshB = allocateStub(StubReadableSwipeRefreshView::class.java)

            // 首次发现立即对齐。
            assertTrue(guard.sync(refreshA, atTop = true, shift = 183) { _, _, _ -> alignCalls++; alignResult })
            assertEquals(1, alignCalls)
            // 滚离顶部且目标未变：零调用（连时钟都不消费）。
            now = 5000L
            assertFalse(guard.sync(refreshA, atTop = false, shift = 183) { _, _, _ -> alignCalls++; alignResult })
            assertEquals(1, alignCalls)
            // 停在顶部但未满 250ms：节流跳过。
            now = 1200L
            assertFalse(guard.sync(refreshA, atTop = true, shift = 183) { _, _, _ -> alignCalls++; alignResult })
            assertEquals(1, alignCalls)
            // 满 250ms 触发漂移复核。
            now = 1250L
            assertTrue(guard.sync(refreshA, atTop = true, shift = 183) { _, _, _ -> alignCalls++; alignResult })
            assertEquals(2, alignCalls)
            // 切到新 Tab（refreshB）且正在刷新：当帧尝试一次后 50ms 内节流，满 50ms 后恢复空闲立即补齐。
            alignResult = false
            now = 1260L
            assertFalse(guard.sync(refreshB, atTop = true, shift = 183) { _, _, _ -> alignCalls++; alignResult })
            assertEquals(3, alignCalls)
            now = 1290L
            assertFalse(guard.sync(refreshB, atTop = true, shift = 183) { _, _, _ -> alignCalls++; alignResult })
            assertEquals(3, alignCalls)
            alignResult = true
            now = 1310L
            assertTrue(guard.sync(refreshB, atTop = true, shift = 183) { _, _, _ -> alignCalls++; alignResult })
            assertEquals(4, alignCalls)
        }

        // HostSwipeRefreshOffsetTracker：同目标在 1 秒内持续被宿主回滚时熔断，切换 shift 或冷却后自动恢复。
        run {
            val tracker = HostSwipeRefreshOffsetTracker(churnLimit = 3, churnWindowMs = 1000L)
            val refresh = allocateStub(StubReadableSwipeRefreshView::class.java)
            // 首次写入不计入抖动。
            val first = tracker.planShiftPacked(refresh, -183, 209, 183, nowMs = 100L)
            assertEquals(0, HostRecyclerAccess.unpackProgressStart(first))
            assertEquals(209, HostRecyclerAccess.unpackProgressEnd(first))
            tracker.recordApplied(refresh, -183, 209, 0, 209, nowMs = 100L)
            // 连续 3 次同目标回滚写入后触发熔断。
            for (step in 1..3) {
                val ts = 100L + step * 50L
                val planned = tracker.planShiftPacked(refresh, -183, 209, 183, nowMs = ts)
                assertEquals(0, HostRecyclerAccess.unpackProgressStart(planned))
                tracker.recordApplied(refresh, -183, 209, 0, 209, nowMs = ts)
            }
            assertEquals(
                HostSwipeRefreshOffsetTracker.ALIGN_SUPPRESSED,
                tracker.planShiftPacked(refresh, -183, 209, 183, nowMs = 300L)
            )
            // 冷却后或 shift 变更自动恢复。
            val afterShiftChange = tracker.planShiftPacked(refresh, -183, 209, 200, nowMs = 350L)
            assertEquals(17, HostRecyclerAccess.unpackProgressStart(afterShiftChange))
            assertEquals(226, HostRecyclerAccess.unpackProgressEnd(afterShiftChange))
            assertEquals(
                -183 to 209,
                HostSwipeRefreshOffsetPolicy.reconcileBase(-183 to 261, -131 to 209, 52 to 261)
            )
        }

        // HostListTopAnchorGuard：有界重试、首项就位即解除、空列表持续等待不消耗额度。
        run {
            val target = allocateStubRecyclerView()
            val guard = HostListTopAnchorGuard(maxAttempts = 2)
            guard.arm(target)
            assertTrue(guard.isArmed)
            var anchorCalls = 0
            // 空列表（未填充子项）：不触发重锚且不解除守卫。
            assertFalse(guard.applyDecision(hasFirstItem = false, firstItemDecoratedTop = Int.MIN_VALUE, paddingTop = 168, childCount = 0) { anchorCalls++ })
            assertTrue(guard.isArmed)
            assertEquals(0, anchorCalls)
            // 首项困在 5dp：最多触发 2 次后停止。
            assertTrue(guard.applyDecision(hasFirstItem = true, firstItemDecoratedTop = 15, paddingTop = 168, childCount = 4) { anchorCalls++ })
            assertTrue(guard.applyDecision(hasFirstItem = true, firstItemDecoratedTop = 15, paddingTop = 168, childCount = 4) { anchorCalls++ })
            assertFalse(guard.applyDecision(hasFirstItem = true, firstItemDecoratedTop = 15, paddingTop = 168, childCount = 4) { anchorCalls++ })
            assertEquals(2, anchorCalls)
            // 首项正常落位（>= paddingTop）立即释放。
            guard.arm(target)
            assertFalse(guard.applyDecision(hasFirstItem = true, firstItemDecoratedTop = 168, paddingTop = 168, childCount = 4) { anchorCalls++ })
            assertFalse(guard.isArmed)
        }

        // HostPreDrawCancelGuard：同目标 1 秒内超限熔断放行绘制，冷却后或切换目标/内边距自动恢复。
        run {
            val guard = HostPreDrawCancelGuard(limit = 3, windowMs = 1000L)
            assertFalse(guard.isSuppressed(nowMs = 100L, targetHash = 1, expectedPadding = 168))
            assertEquals(HostPreDrawCancelGuard.Decision.ALLOW_CANCEL, guard.record(100L, 1, 168))
            assertEquals(HostPreDrawCancelGuard.Decision.ALLOW_CANCEL, guard.record(120L, 1, 168))
            assertEquals(HostPreDrawCancelGuard.Decision.ALLOW_CANCEL, guard.record(140L, 1, 168))
            assertEquals(HostPreDrawCancelGuard.Decision.TRIPPED_NOW, guard.record(160L, 1, 168))
            assertTrue(guard.isSuppressed(200L, 1, 168))
            assertEquals(HostPreDrawCancelGuard.Decision.SUPPRESSED, guard.record(200L, 1, 168))
            // 冷却结束后自动恢复。
            assertFalse(guard.isSuppressed(1160L, 1, 168))
            assertEquals(HostPreDrawCancelGuard.Decision.ALLOW_CANCEL, guard.record(1160L, 1, 168))
            // 再次熔断后切换目标或期望内边距立即重置。
            assertEquals(HostPreDrawCancelGuard.Decision.ALLOW_CANCEL, guard.record(1170L, 1, 168))
            assertEquals(HostPreDrawCancelGuard.Decision.ALLOW_CANCEL, guard.record(1180L, 1, 168))
            assertEquals(HostPreDrawCancelGuard.Decision.TRIPPED_NOW, guard.record(1190L, 1, 168))
            assertTrue(guard.isSuppressed(1200L, 1, 168))
            assertFalse(guard.isSuppressed(1200L, 2, 168))
            assertEquals(HostPreDrawCancelGuard.Decision.ALLOW_CANCEL, guard.record(1200L, 2, 168))
        }

        // topFusionFadeShrinksAndTracksLiveDensity
        val tall = HostTopFusionPolicy.bandHeight(240)
        val short = HostTopFusionPolicy.bandHeight(120)
        assertTrue(short < tall)
        val endNormalDensity = HostTopFusionPolicy.fadeEndFraction(160, density = 2f, statusBarInset = 60, bandHeight = tall)
        val endHighDensity = HostTopFusionPolicy.fadeEndFraction(160, density = 4f, statusBarInset = 60, bandHeight = tall)
        assertTrue(endHighDensity < endNormalDensity)

        // khomeChurnTrackerIgnoresTargetChangesAndTripsOnlyOnHostRollbacks
        val tracker = HostKhomeTopFloat.ChurnTracker(
            limit = HostKhomeFloatPolicy.CHURN_LIMIT,
            windowMs = HostKhomeFloatPolicy.CHURN_WINDOW_MS
        )
        assertFalse(tracker.record(targetOffset = 180, pageSignature = 11L, wroteLayout = true, nowMs = 100L))
        assertFalse(tracker.record(targetOffset = 210, pageSignature = 11L, wroteLayout = true, nowMs = 120L))
        assertFalse(tracker.record(targetOffset = 210, pageSignature = 22L, wroteLayout = true, nowMs = 140L))
        assertEquals(0, tracker.count)
        assertFalse(tracker.record(targetOffset = 210, pageSignature = 22L, wroteLayout = true, nowMs = 200L))
        assertEquals(1, tracker.count)
        assertFalse(tracker.record(targetOffset = 210, pageSignature = 22L, wroteLayout = true, nowMs = 2_000L))
        assertEquals(1, tracker.count)
        for (step in 2..HostKhomeFloatPolicy.CHURN_LIMIT) {
            assertFalse(tracker.record(targetOffset = 210, pageSignature = 22L, wroteLayout = true, nowMs = 2_010L + step * 10L))
        }
        assertTrue(tracker.record(targetOffset = 210, pageSignature = 22L, wroteLayout = true, nowMs = 2_150L))
    }
}

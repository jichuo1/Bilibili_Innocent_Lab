// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip

import android.content.Context
import android.content.res.Configuration
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.LivePipEdgeHideFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerPortTestRegistrar
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip.LivePipEdgeHidePolicy.EdgeSide
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip.LivePipEdgeHidePolicy.HandleReleaseAction
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip.LivePipEdgeHidePolicy.WindowBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePipEdgeHidePolicyTest {
    private val portraitBounds = WindowBounds(
        screenWidth = 1080,
        screenHeight = 2400,
        safeLeft = 0,
        safeTop = 108,
        safeRight = 0,
        safeBottom = 48
    )

    private val landscapeCutoutLeftBounds = WindowBounds(
        screenWidth = 2400,
        screenHeight = 1080,
        safeLeft = 112,
        safeTop = 0,
        safeRight = 0,
        safeBottom = 48
    )

    private val windowW = 480
    private val windowH = 270
    private val peekPx = 78
    private val edgeMarginPx = 36
    private val vertMarginPx = 36
    private val flingPx = 2550f
    private val cancelInwardPx = 150f

    @Test
    fun `stashed and expanded positions respect screen edges and landscape display cutouts`() {
        assertEquals(78 - 480, LivePipEdgeHidePolicy.stashedX(EdgeSide.LEFT, windowW, portraitBounds, peekPx))
        assertEquals(1080 - 78, LivePipEdgeHidePolicy.stashedX(EdgeSide.RIGHT, windowW, portraitBounds, peekPx))
        assertEquals(36, LivePipEdgeHidePolicy.expandedX(EdgeSide.LEFT, windowW, portraitBounds, edgeMarginPx))
        assertEquals(1080 - 36 - 480, LivePipEdgeHidePolicy.expandedX(EdgeSide.RIGHT, windowW, portraitBounds, edgeMarginPx))

        // 横屏左侧挖孔时，拉手应停在安全左边界内侧而不是埋进挖孔区。
        assertEquals(
            112 + 78 - 480,
            LivePipEdgeHidePolicy.stashedX(EdgeSide.LEFT, windowW, landscapeCutoutLeftBounds, peekPx)
        )
        assertEquals(
            112 + 36,
            LivePipEdgeHidePolicy.expandedX(EdgeSide.LEFT, windowW, landscapeCutoutLeftBounds, edgeMarginPx)
        )
    }

    @Test
    fun `drop target requires overshoot ratio or outward fling and honors inward cancel`() {
        // 未越界或轻微贴边不触发隐藏。
        assertNull(
            LivePipEdgeHidePolicy.resolveDropTarget(0, 0f, windowW, portraitBounds, flingPx, cancelInwardPx)
        )
        assertNull(
            LivePipEdgeHidePolicy.resolveDropTarget(-120, -200f, windowW, portraitBounds, flingPx, cancelInwardPx)
        )

        // 右侧拖出 >= 35%（168px）无反向速度 -> 贴右侧隐藏。
        val rightThresholdX = 1080 - 480 + 168
        assertEquals(
            EdgeSide.RIGHT,
            LivePipEdgeHidePolicy.resolveDropTarget(rightThresholdX, 0f, windowW, portraitBounds, flingPx, cancelInwardPx)
        )

        // 虽然已拖出 45%，但用户正在明显向左回拉 -> 取消隐藏。
        assertNull(
            LivePipEdgeHidePolicy.resolveDropTarget(rightThresholdX + 60, -260f, windowW, portraitBounds, flingPx, cancelInwardPx)
        )

        // 左侧只拖出 15% 但快速向左轻甩 -> 触发贴左侧隐藏。
        val leftFlingX = -(480 * 0.15f).toInt()
        assertEquals(
            EdgeSide.LEFT,
            LivePipEdgeHidePolicy.resolveDropTarget(leftFlingX, -3000f, windowW, portraitBounds, flingPx, cancelInwardPx)
        )

        // 左侧只拖出 5%，即便速度很大也避免误触。
        assertNull(
            LivePipEdgeHidePolicy.resolveDropTarget(-24, -4000f, windowW, portraitBounds, flingPx, cancelInwardPx)
        )
    }

    @Test
    fun `visual reveal finishes before full expand so live video never leaves a blank gap`() {
        assertEquals(1f, LivePipEdgeHidePolicy.handleAlpha(0f), 0.001f)
        assertEquals(78f, LivePipEdgeHidePolicy.childShiftDeltaX(EdgeSide.RIGHT, peekPx, 0f), 0.001f)
        assertEquals(-78f, LivePipEdgeHidePolicy.childShiftDeltaX(EdgeSide.LEFT, peekPx, 0f), 0.001f)

        // 展开到 35% 时拉手已完全淡出、宿主画面完全归位。
        assertEquals(0f, LivePipEdgeHidePolicy.handleAlpha(0.35f), 0.001f)
        assertEquals(0f, LivePipEdgeHidePolicy.childShiftDeltaX(EdgeSide.RIGHT, peekPx, 0.35f), 0.001f)
        assertEquals(0f, LivePipEdgeHidePolicy.childShiftDeltaX(EdgeSide.LEFT, peekPx, 0.35f), 0.001f)
        assertEquals(0f, LivePipEdgeHidePolicy.handleAlpha(1f), 0.001f)
    }

    @Test
    fun `handle release expands on outward drag or fling and re-stashes otherwise`() {
        val stashedRight = LivePipEdgeHidePolicy.stashedX(EdgeSide.RIGHT, windowW, portraitBounds, peekPx)
        val expandedRight = LivePipEdgeHidePolicy.expandedX(EdgeSide.RIGHT, windowW, portraitBounds, edgeMarginPx)

        // 拉出不足 25% 且无高速甩出 -> 回弹收起。
        val smallPull = stashedRight + ((expandedRight - stashedRight) * 0.15f).toInt()
        assertEquals(
            HandleReleaseAction.STASH,
            LivePipEdgeHidePolicy.resolveHandleRelease(
                EdgeSide.RIGHT, smallPull, 0f, windowW, portraitBounds, peekPx, edgeMarginPx, flingPx
            )
        )

        // 拉出 >= 25% -> 展开。
        val widePull = stashedRight + ((expandedRight - stashedRight) * 0.30f).toInt()
        assertEquals(
            HandleReleaseAction.EXPAND,
            LivePipEdgeHidePolicy.resolveHandleRelease(
                EdgeSide.RIGHT, widePull, 0f, windowW, portraitBounds, peekPx, edgeMarginPx, flingPx
            )
        )

        // 拉出很少但向左快速甩出 -> 展开。
        assertEquals(
            HandleReleaseAction.EXPAND,
            LivePipEdgeHidePolicy.resolveHandleRelease(
                EdgeSide.RIGHT, smallPull, -3200f, windowW, portraitBounds, peekPx, edgeMarginPx, flingPx
            )
        )

        // 拉出很多但向右甩回边缘 -> 收起。
        assertEquals(
            HandleReleaseAction.STASH,
            LivePipEdgeHidePolicy.resolveHandleRelease(
                EdgeSide.RIGHT, widePull, 3200f, windowW, portraitBounds, peekPx, edgeMarginPx, flingPx
            )
        )
    }

    @Test
    fun `vertical clamping and rotation fraction preserve safe position across portrait landscape and foldables`() {
        val minY = LivePipEdgeHidePolicy.minSafeY(portraitBounds, vertMarginPx)
        val maxY = LivePipEdgeHidePolicy.maxSafeY(windowH, portraitBounds, vertMarginPx)
        assertEquals(144, minY)
        assertEquals(2400 - 48 - 36 - 270, maxY)
        assertEquals(minY, LivePipEdgeHidePolicy.clampY(-100, windowH, portraitBounds, vertMarginPx))
        assertEquals(maxY, LivePipEdgeHidePolicy.clampY(9999, windowH, portraitBounds, vertMarginPx))

        val midY = (minY + maxY) / 2
        val frac = LivePipEdgeHidePolicy.yFraction(midY, windowH, portraitBounds, vertMarginPx)
        assertEquals(0.5f, frac, 0.01f)

        val rotatedY = LivePipEdgeHidePolicy.yFromFraction(frac, windowH, landscapeCutoutLeftBounds, vertMarginPx)
        val landMin = LivePipEdgeHidePolicy.minSafeY(landscapeCutoutLeftBounds, vertMarginPx)
        val landMax = LivePipEdgeHidePolicy.maxSafeY(windowH, landscapeCutoutLeftBounds, vertMarginPx)
        assertTrue(rotatedY in landMin..landMax)
        assertEquals((landMin + landMax) / 2, rotatedY)

        // 窗口比可用高度还高时不得崩溃或产生倒挂区间。
        val tinyBounds = WindowBounds(screenWidth = 600, screenHeight = 300, safeTop = 40, safeBottom = 20)
        val centered = LivePipEdgeHidePolicy.clampY(999, 400, tinyBounds, 36)
        assertEquals(-40, centered)
    }

    @Test
    fun `clampRestoredOnAttach rescues windows persisted off-screen without disturbing normal positions`() {
        assertNull(
            LivePipEdgeHidePolicy.clampRestoredOnAttach(
                x = 500, y = 400, windowWidth = windowW, windowHeight = windowH,
                bounds = portraitBounds, edgeMarginPx = edgeMarginPx,
                verticalMarginPx = vertMarginPx, minVisiblePx = 120
            )
        )
        val rescuedLeft = LivePipEdgeHidePolicy.clampRestoredOnAttach(
            x = -410, y = 20, windowWidth = windowW, windowHeight = windowH,
            bounds = portraitBounds, edgeMarginPx = edgeMarginPx,
            verticalMarginPx = vertMarginPx, minVisiblePx = 120
        )
        assertNotNull(rescuedLeft)
        assertEquals(36 to 144, rescuedLeft)

        val rescuedRight = LivePipEdgeHidePolicy.clampRestoredOnAttach(
            x = 1002, y = 2380, windowWidth = windowW, windowHeight = windowH,
            bounds = portraitBounds, edgeMarginPx = edgeMarginPx,
            verticalMarginPx = vertMarginPx, minVisiblePx = 120
        )
        assertNotNull(rescuedRight)
        assertEquals((1080 - 36 - 480) to (2400 - 48 - 36 - 270), rescuedRight)

        // 水平有效但垂直离屏：保留 X 仅把 Y 夹回可见区；正常状态栏偏移下的窗口不受干扰。
        assertNull(
            LivePipEdgeHidePolicy.clampRestoredOnAttach(
                x = 500, y = 36, windowWidth = windowW, windowHeight = windowH,
                bounds = portraitBounds, edgeMarginPx = edgeMarginPx,
                verticalMarginPx = vertMarginPx, minVisiblePx = 120,
                usesStatusBarOriginOffset = true
            )
        )
        val rescuedOffBottom = LivePipEdgeHidePolicy.clampRestoredOnAttach(
            x = 500, y = 2350, windowWidth = windowW, windowHeight = windowH,
            bounds = portraitBounds, edgeMarginPx = edgeMarginPx,
            verticalMarginPx = vertMarginPx, minVisiblePx = 120,
            usesStatusBarOriginOffset = true
        )
        assertEquals(500 to (2400 - 48 - 36 - 270 - portraitBounds.safeTop), rescuedOffBottom)

        val rescuedOffTop = LivePipEdgeHidePolicy.clampRestoredOnAttach(
            x = 500, y = -260, windowWidth = windowW, windowHeight = windowH,
            bounds = portraitBounds, edgeMarginPx = edgeMarginPx,
            verticalMarginPx = vertMarginPx, minVisiblePx = 120,
            usesStatusBarOriginOffset = false
        )
        assertEquals(500 to (portraitBounds.safeTop + vertMarginPx), rescuedOffTop)
    }

    @Test
    fun `handle local position and gesture exclusion rect stay anchored and bounded`() {
        assertEquals(0f, LivePipEdgeHidePolicy.handleLocalX(EdgeSide.RIGHT, windowW, peekPx), 0.001f)
        assertEquals((windowW - peekPx).toFloat(), LivePipEdgeHidePolicy.handleLocalX(EdgeSide.LEFT, windowW, peekPx), 0.001f)

        // 竖屏高小窗（height=900）手势豁免矩形应被限制在 maxHeightPx 内并居中。
        val rectRight = LivePipEdgeHidePolicy.gestureExclusionRect(
            EdgeSide.RIGHT, windowW, 900, peekPx, maxHeightPx = 480
        )
        assertEquals(LivePipEdgeHidePolicy.IntRect(0, 210, 78, 690), rectRight)

        val rectLeft = LivePipEdgeHidePolicy.gestureExclusionRect(
            EdgeSide.LEFT, windowW, 270, peekPx, maxHeightPx = 480
        )
        assertEquals(LivePipEdgeHidePolicy.IntRect(402, 0, 480, 270), rectLeft)
    }

    @Test
    fun `handle drag clamp stays strictly between stashed and expanded bounds on both sides`() {
        val rightStashed = LivePipEdgeHidePolicy.stashedX(EdgeSide.RIGHT, windowW, portraitBounds, peekPx)
        val rightExpanded = LivePipEdgeHidePolicy.expandedX(EdgeSide.RIGHT, windowW, portraitBounds, edgeMarginPx)
        assertEquals(rightExpanded, LivePipEdgeHidePolicy.clampHandleDragX(EdgeSide.RIGHT, 100, windowW, portraitBounds, peekPx, edgeMarginPx))
        assertEquals(rightStashed, LivePipEdgeHidePolicy.clampHandleDragX(EdgeSide.RIGHT, 2000, windowW, portraitBounds, peekPx, edgeMarginPx))

        val leftStashed = LivePipEdgeHidePolicy.stashedX(EdgeSide.LEFT, windowW, portraitBounds, peekPx)
        val leftExpanded = LivePipEdgeHidePolicy.expandedX(EdgeSide.LEFT, windowW, portraitBounds, edgeMarginPx)
        assertEquals(leftStashed, LivePipEdgeHidePolicy.clampHandleDragX(EdgeSide.LEFT, -999, windowW, portraitBounds, peekPx, edgeMarginPx))
        assertEquals(leftExpanded, LivePipEdgeHidePolicy.clampHandleDragX(EdgeSide.LEFT, 999, windowW, portraitBounds, peekPx, edgeMarginPx))
    }

    @Test
    fun `raw horizontal velocity tracker measures screen-space speed and ignores stale samples`() {
        val tracker = LivePipEdgeHidePolicy.RawHorizontalVelocityTracker()
        assertEquals(0f, tracker.velocityPxPerSec(), 0.001f)
        tracker.addSample(0L, 100f)
        assertEquals(0f, tracker.velocityPxPerSec(), 0.001f)

        // 0ms..500ms 停顿后再在 500..550ms 内快速向右滑动 150px -> 应只取最近 120ms 窗口得 +3000 px/s。
        tracker.addSample(500L, 100f)
        tracker.addSample(550L, 250f)
        assertEquals(3000f, tracker.velocityPxPerSec(), 1f)

        // 反向甩动向左 -100px / 50ms -> -2000 px/s。
        tracker.reset()
        tracker.addSample(1000L, 600f)
        tracker.addSample(1050L, 500f)
        assertEquals(-2000f, tracker.velocityPxPerSec(), 1f)

        // 覆盖环形缓冲超过容量后仍能正确计算速度。
        tracker.reset()
        for (i in 0..12) {
            tracker.addSample(i * 16L, i * 32f)
        }
        assertEquals(2000f, tracker.velocityPxPerSec(), 1f)
    }

    @Test
    fun `cutout shift, compact handle height, gravity guard, and no-limits Y restoration stay exact`() {
        // 横屏挖孔侧（safeLeft=96）收起时额外移出挖孔宽度，防止画面在刘海区露边。
        assertEquals(-(peekPx + 96).toFloat(), LivePipEdgeHidePolicy.childShiftDeltaX(EdgeSide.LEFT, peekPx, 0f, cutoutInsetPx = 96), 0.001f)
        assertEquals((peekPx + 64).toFloat(), LivePipEdgeHidePolicy.childShiftDeltaX(EdgeSide.RIGHT, peekPx, 0f, cutoutInsetPx = 64), 0.001f)
        assertEquals(0f, LivePipEdgeHidePolicy.childShiftDeltaX(EdgeSide.LEFT, peekPx, 0.35f, cutoutInsetPx = 96), 0.001f)

        // 拉手高度限制在 112dp（336px@3x）并居中，100% 落于 160dp（480px@3x）手势豁免区内。
        assertEquals(336, LivePipEdgeHidePolicy.handleHeight(windowHeight = 900, maxHandleHeightPx = 336))
        assertEquals(282f, LivePipEdgeHidePolicy.handleLocalY(windowHeight = 900, handleHeightPx = 336), 0.001f)
        assertEquals(220, LivePipEdgeHidePolicy.handleHeight(windowHeight = 220, maxHandleHeightPx = 336))
        assertEquals(0f, LivePipEdgeHidePolicy.handleLocalY(windowHeight = 220, handleHeightPx = 220), 0.001f)

        // Gravity 坐标守卫：仅允许 TOP + 绝对 LEFT（含 LTR START / RTL END）。
        assertTrue(LivePipEdgeHidePolicy.isTopLeftGravity(Gravity.TOP or Gravity.LEFT, isRtl = false))
        assertTrue(LivePipEdgeHidePolicy.isTopLeftGravity(Gravity.TOP or Gravity.START, isRtl = false))
        assertFalse(LivePipEdgeHidePolicy.isTopLeftGravity(Gravity.TOP or Gravity.START, isRtl = true))
        assertTrue(LivePipEdgeHidePolicy.isTopLeftGravity(Gravity.TOP or Gravity.END, isRtl = true))
        assertFalse(LivePipEdgeHidePolicy.isTopLeftGravity(Gravity.TOP or Gravity.RIGHT, isRtl = false))
        assertFalse(LivePipEdgeHidePolicy.isTopLeftGravity(Gravity.BOTTOM or Gravity.LEFT, isRtl = false))
        assertFalse(LivePipEdgeHidePolicy.isTopLeftGravity(Gravity.CENTER, isRtl = false))

        // NO_LIMITS / IN_SCREEN 标志判定与 Y 坐标无跳变还原（含旋屏后 safeTop 变化）。
        val noLimits = WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val inScreen = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        assertTrue(LivePipEdgeHidePolicy.needsStatusBarOriginOffset(0, noLimits, inScreen))
        assertFalse(LivePipEdgeHidePolicy.needsStatusBarOriginOffset(noLimits, noLimits, inScreen))
        assertFalse(LivePipEdgeHidePolicy.needsStatusBarOriginOffset(inScreen, noLimits, inScreen))
        assertFalse(LivePipEdgeHidePolicy.needsStatusBarOriginOffset(noLimits or inScreen, noLimits, inScreen))

        // 原窗口 Y=36（距状态栏底 36px）-> NO_LIMITS 屏幕 Y=108+36=144 -> 还原后必须仍为 36，零状态栏双倍下跳！
        val restoredPortraitY = LivePipEdgeHidePolicy.screenYToWindowY(
            screenY = portraitBounds.safeTop + vertMarginPx,
            windowHeight = windowH,
            bounds = portraitBounds,
            verticalMarginPx = vertMarginPx
        )
        assertEquals(vertMarginPx, restoredPortraitY)

        // 贴边期间旋屏至横屏（safeTop=0）：应以当前横屏 safeTop=0 换算，无负值或旧状态栏残余偏移。
        val restoredLandscapeY = LivePipEdgeHidePolicy.screenYToWindowY(
            screenY = 200,
            windowHeight = windowH,
            bounds = landscapeCutoutLeftBounds,
            verticalMarginPx = vertMarginPx
        )
        assertEquals(200, restoredLandscapeY)
    }

    private interface FakeTouchHandler
    private open class FakeLivePlayerWindowView(context: Context) : ViewGroup(context) {
        private var touchHandler: FakeTouchHandler? = null
        fun setOnTouchHandler(handler: FakeTouchHandler?) { touchHandler = handler }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
        override fun onTouchEvent(event: MotionEvent?): Boolean = false
        override fun onConfigurationChanged(newConfig: Configuration?) = Unit
        override fun onDetachedFromWindow() = Unit
    }

    private class FakeWindowRootLayout(context: Context) : ViewGroup(context) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
        override fun onAttachedToWindow() = Unit
    }

    @Test
    fun `installer resolves touchHandler field without obfuscated names and preserves fixed coverage denominator`() {
        val field = requireNotNull(LivePipEdgeHideFeatureInstaller.findTouchHandlerField(FakeLivePlayerWindowView::class.java))
        assertEquals(FakeTouchHandler::class.java, field.type)

        fun loaderWith(mapping: Map<String, Class<*>>): ClassLoader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> =
                mapping[name] ?: if (name.startsWith("com.bilibili.bililive.")) throw ClassNotFoundException(name)
                else super.loadClass(name, resolve)
        }

        // 全部 4 个钩子（attach/touch/config/detach）到位 -> 4/4 complete=true
        val fullCov = mutableListOf<Pair<String, FeatureInstallResult>>()
        val fullStatus = mutableMapOf<String, String>()
        val fullLoader = loaderWith(
            mapOf(
                LivePipEdgeHideFeatureInstaller.LIVE_PLAYER_WINDOW_CLASS to FakeLivePlayerWindowView::class.java,
                LivePipEdgeHideFeatureInstaller.WINDOW_ROOT_LAYOUT_CLASS to FakeWindowRootLayout::class.java
            )
        )
        val fullEnv = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = fullLoader,
            hookPoints = HookPointRegistry(fullLoader),
            registrar = PlayerPortTestRegistrar(),
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { k, v -> fullStatus[k] = v },
            postToMain = { it() },
            capabilityEvidence = { id, res -> fullCov += id to res }
        )
        val fullRes = LivePipEdgeHideFeatureInstaller(enabled = true).install(fullEnv)
        assertTrue(fullRes is FeatureInstallResult.Installed && fullRes.complete && fullRes.hookCount == 4)
        assertEquals("success", fullStatus["live_pip_edge_hide_status"])
        assertEquals(listOf(LivePipEdgeHideFeatureInstaller.ID to FeatureInstallResult.Installed(4, complete = true)), fullCov)

        // 缺失 WindowRootConstraintLayout 时分母仍固定为 4（报 partial:3/4，严禁缩分母伪装 success）
        val partialCov = mutableListOf<Pair<String, FeatureInstallResult>>()
        val partialStatus = mutableMapOf<String, String>()
        val partialLoader = loaderWith(
            mapOf(LivePipEdgeHideFeatureInstaller.LIVE_PLAYER_WINDOW_CLASS to FakeLivePlayerWindowView::class.java)
        )
        val partialEnv = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = partialLoader,
            hookPoints = HookPointRegistry(partialLoader),
            registrar = PlayerPortTestRegistrar(),
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { k, v -> partialStatus[k] = v },
            postToMain = { it() },
            capabilityEvidence = { id, res -> partialCov += id to res }
        )
        val partialRes = LivePipEdgeHideFeatureInstaller(enabled = true).install(partialEnv)
        assertTrue(partialRes is FeatureInstallResult.Installed && !partialRes.complete && partialRes.hookCount == 3)
        assertEquals("partial:3/4", partialStatus["live_pip_edge_hide_status"])
        assertEquals(listOf(LivePipEdgeHideFeatureInstaller.ID to FeatureInstallResult.Installed(3, complete = false)), partialCov)

        // 关闭开关或非主进程跳过安装。
        assertTrue(LivePipEdgeHideFeatureInstaller(enabled = false).install(fullEnv) is FeatureInstallResult.Skipped)

        // 必选 touch Hook 失败时不得注册任何残留 attach/config/detach Hook，且能力证据必须报 Skipped。
        val failingRegistrar = object : com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookRegistrar by PlayerPortTestRegistrar() {
            val registered = mutableListOf<String>()
            override fun exact(
                id: String,
                owner: Class<*>,
                methodName: String,
                vararg parameterTypes: Class<*>,
                block: com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator.() -> Unit
            ) {
                if (id == "${LivePipEdgeHideFeatureInstaller.ID}.touch") error("Injected touch hook failure")
                registered += id
            }
        }
        val failCov = mutableListOf<Pair<String, FeatureInstallResult>>()
        val failStatus = mutableMapOf<String, String>()
        val failEnv = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = fullLoader,
            hookPoints = HookPointRegistry(fullLoader),
            registrar = failingRegistrar,
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { k, v -> failStatus[k] = v },
            postToMain = { it() },
            capabilityEvidence = { id, res -> failCov += id to res }
        )
        val failRes = LivePipEdgeHideFeatureInstaller(enabled = true).install(failEnv)
        assertTrue(failRes is FeatureInstallResult.Skipped)
        assertTrue("touch Hook 失败时不得残留其他 Hook", failingRegistrar.registered.isEmpty())
        assertEquals("missing-touch-hook", failStatus["live_pip_edge_hide_status"])
        assertEquals(
            listOf(LivePipEdgeHideFeatureInstaller.ID to FeatureInstallResult.Skipped("missing-live-pip-touch-hook")),
            failCov
        )
    }
}

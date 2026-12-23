// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 悬浮栏安全区与顶栏渐隐跑在宿主进程的预绘制、布局和绘制回调里。
 * lint 的 `NewApi` 不管类型引用，JVM 单测也不做 ART 类解析，这里守住两条真机才会暴露的线：
 * API 31 类型不漏出隔离层，宿主栈上的入口不让模块异常逃逸。
 */
class HostDockChromeDisciplineContractTest {
    private val readerName = "com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostDockClearanceReader"

    class UnguardedFixture {
        fun leaksUnavailableType(value: android.view.RoundedCorner?): Boolean = value != null
    }

    private class Api30LinkageLoader(parent: ClassLoader, private val target: String) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name.startsWith("android.view.RoundedCorner")) throw ClassNotFoundException(name)
            if (!name.startsWith(target)) return super.loadClass(name, resolve)
            synchronized(this) {
                val loaded = findLoadedClass(name) ?: run {
                    val path = name.replace('.', '/') + ".class"
                    val bytes = parent.getResourceAsStream(path)?.use { it.readBytes() }
                        ?: throw ClassNotFoundException(name)
                    defineClass(name, bytes, 0, bytes.size)
                }
                if (resolve) resolveClass(loaded)
                return loaded
            }
        }
    }

    @Test
    fun `shared dock clearance reader links without api 31 rounded corner and isolates version checks`() {
        val parentLoader = checkNotNull(javaClass.classLoader)
        val name = UnguardedFixture::class.java.name
        val fixtureLoader = Api30LinkageLoader(parentLoader, name)
        assertThrows(LinkageError::class.java) { Class.forName(name, false, fixtureLoader).declaredMethods }

        val loader = Api30LinkageLoader(parentLoader, readerName)
        val readerClass = Class.forName(readerName, false, loader)
        assertSame(loader, readerClass.classLoader)
        assertTrue(readerClass.declaredMethods.isNotEmpty())
        val references = readerClass.declaredMethods.flatMap { it.parameterTypes.toList() + it.returnType } +
            readerClass.declaredFields.map { it.type }
        assertFalse(references.any { it.name.startsWith("android.view.RoundedCorner") })

        val reader = SourceContract.read("hook/hostui/common/HostDockClearance.kt")
        assertFalse(reader.contains("RoundedCorner"))
        assertTrue(reader.contains("AndroidVersion.isAtLeast(AndroidVersion.S)"))
        assertTrue(reader.contains("HostDockCornerApi31.bottomIntrusion"))
        val isolation = SourceContract.read("hook/hostui/common/HostDockCornerApi31.kt")
        assertTrue(isolation.contains("@RequiresApi(31)"))
        assertTrue(isolation.contains("@DoNotInline"))

        assertTrue(reader.contains("ViewCompat.getRootWindowInsets"))
        // 手写版本分支曾在 minSdk 27 上直接调用 API 28 的 DisplayCutout。
        for (legacy in listOf("Build.VERSION", "systemWindowInset", "displayCutout?.", "WindowInsets.Type", "android.view.WindowInsets")) {
            assertFalse("Legacy inset access came back: $legacy", reader.contains(legacy))
        }
    }

    @Test
    fun `host stack dock, fade, scroll tail, and value ledger keep guard and ownership discipline`() {
        val reader = SourceContract.read("hook/hostui/common/HostDockClearance.kt")
        assertTrue(reader.contains("HostThreadGuard.call(\"host.dock.clearance\""))
        assertTrue(reader.contains("HostThreadGuard.call(\"host.dock.side\""))
        val fade = SourceContract.read("hook/hostui/top/HostTopTabEdgeFade.kt")
        for (key in listOf("host.top.fade.draw", "host.top.fade.layout", "host.top.fade.attach", "host.top.fade.detach")) {
            assertTrue("Unguarded host entry: $key", fade.contains("HostThreadGuard.run(\"$key\""))
        }
        // 原生 fading edge 只能画竖直硬线；边界形状由共用的圆弧遮罩负责。
        assertFalse(fade.contains("FadingEdge"))
        val compose = SourceContract.read("hook/hostui/chrome/HostComposeTopTabFade.kt")
        assertTrue("Module failures must fall open to the host's plain draw", compose.contains("fail(failure, onError)"))
        assertTrue("Host exceptions must keep their identity", compose.contains("throw failure.targetException"))

        val entry = SourceContract.read("hook/HookEntry.kt")
        assertTrue(entry.contains("edgeFade = prefs.getBoolean(FeaturePreferences.HOST_TOP_BAR_LIQUID_GLASS, false)"))
        val centering = SourceContract.read("hook/hostui/chrome/HostComposeTopTabCentering.kt")
        assertTrue(centering.contains("if (edgeFade) HostComposeTopTabFade.resolve(loader, fadeError) else null"))
        // 可选的渐隐失败不能把居中报成错误，也不能丢掉居中的位置观察。
        assertTrue(centering.contains("runCatching { fade.decorate(sized, root.state::edges, fadeError) }.onFailure(fadeError).getOrDefault(sized)"))

        assertTrue(fade.contains("if (scroll.layerType != View.LAYER_TYPE_HARDWARE) return@run"))
        val island = SourceContract.read("hook/hostui/top/HostTopIslandBinding.kt")
        assertTrue(island.contains("tabsCanScrollRight = canScrollTabs(scroll, 1)"))
        assertTrue(island.contains("scroll.scrollX < scroll.tabScrollRange()"))

        assertTrue(fade.contains("HostChromeValueLedger<HorizontalScrollView, Int>"))
        assertFalse(fade.contains("class Ownership"))
        val bottom = SourceContract.read("hook/hostui/bottom/HostBottomBarFxController.kt")
        assertTrue(bottom.contains("HostChromeValueLedger<TextView, Float>"))
    }

    @Test
    fun `compose chrome modifier decoration stays in composition phase Updater and applyChanges only tracks LayoutNode`() {
        val hooks = SourceContract.read("hook/hostui/chrome/HostComposeChromeHooks.kt")
        val modifierHook = hooks
            .after("\"host_chrome.compose.modifier\"")
            .before("\"host_chrome.compose.native_modifier\"")
        assertTrue("Chrome Modifier decoration must hook Updater.set-impl during Composition", modifierHook.contains("api.updater.declaringClass"))
        assertTrue("Chrome Modifier decoration must filter by ComposeUiNode.SetModifier setter", modifierHook.contains("argOrNull(2) !== api.setter"))
        assertFalse("Chrome Modifier decoration must not run on LayoutNode.setModifier (scopes are already popped in applyChanges)", modifierHook.contains("api.applyModifier"))

        val nativeTrack = hooks
            .after("\"host_chrome.compose.native_modifier\"")
            .before("val touchReady =")
        assertTrue("Native LayoutNode tracking must stay on concrete LayoutNode.setModifier", nativeTrack.contains("api.applyModifier.declaringClass"))
        assertTrue("Native LayoutNode tracking must look up decorated modifier by identity instead of composition scope", nativeTrack.contains("painter(modifier)"))

        val labels = SourceContract.read("hook/hostui/chrome/HostComposeBottomLabels.kt")
        val labelHook = labels
            .after("\"host_chrome.compose.item_semantics\"")
            .before("for (text in texts)")
        assertTrue("Bottom label semantics must hook Updater.set-impl during Composition before child Text runs", labelHook.contains("api.updater.declaringClass"))
        assertTrue(labelHook.contains("argOrNull(2) !== api.setter"))
        assertFalse(labelHook.contains("api.applyModifier"))

        val centering = SourceContract.read("hook/hostui/chrome/HostComposeTopTabCentering.kt")
        val centeringHook = centering
            .after("\"home.top.centering.position\"")
            .before("if (fade != null)")
        assertTrue("Top tab centering must hook Updater.set-impl during Composition", centeringHook.contains("access.updater.declaringClass"))
        assertTrue(centeringHook.contains("argOrNull(2) !== access.setter"))
        assertFalse(centeringHook.contains("access.applyModifier"))

        // khome 底栏 View 层宿主托管经由 HostChromeValueLedger 记账，且冷启动/切后台恢复顺序不得退化。
        val bottomFloat = SourceContract.read("hook/hostui/chrome/HostKhomeBottomFloat.kt")
        assertTrue(bottomFloat.contains("HostChromeValueLedger<ViewGroup, MarginSpec>"))
        assertTrue(bottomFloat.contains("HostChromeValueLedger<ViewGroup, Boolean>"))
        assertTrue(bottomFloat.contains("HostDockClearanceReader"))

        val painter = SourceContract.read("hook/hostui/chrome/HostComposeChromePainter.kt")
        val buildBody = painter.after("private fun build(").before("private fun updateSessionGeometryInPlace(")
        val wakeAssign = buildBody.indexOf("target.wake = ::wake")
        val preDrawAdd = buildBody.indexOf("it.addOnPreDrawListener(preDraw)")
        val prismCreate = buildBody.indexOf("LumenPrismGlass(")
        val bindSource = buildBody.indexOf("active.bindSource(")
        assertTrue("target.wake must be installed before LumenPrismGlass/bindSource", wakeAssign in 0 until prismCreate && wakeAssign < bindSource)
        assertTrue("painter preDraw listener must register before LumenSurfaceSession Group", preDrawAdd in 0 until prismCreate && preDrawAdd < bindSource)
        assertTrue("build must trigger initial content refresh after binding", buildBody.contains("active.notifyContentChanged()"))

        val focusBody = painter.after("private val windowFocusChanged =").before("init {")
        assertTrue("Regaining focus must re-arm backdrop discovery", focusBody.contains("requestBackdropRefresh()"))
        assertTrue("Regaining focus must notify content refresh after background graphics release", focusBody.contains("session?.notifyContentChanged()"))

        // 平行视界/分屏热切换防 0px 死锁与异常安全契约：
        // 1. ensureRuntimeObservers 在 failed 后拒重挂并先去重再注册 layoutChanged，release(dispose=true) 清理 lease；
        // 2. HostComposeDynamicDockLayout 保留 >=1px 内容高度、使用 nativeCall 解包且在 placement 内吞掉模块故障；
        // 3. updateTabs 在动态布局路径下禁止因宽度变化清空全部 modifier 缓存；
        // 4. HostDockClearanceReader 在 pre-layout 未同步时拒绝用过时 width/height 虚扣保留区。
        val attachBody = painter.after("override fun onViewAttachedToWindow(").before("override fun onViewDetachedFromWindow(")
        val observersBody = painter.after("private fun ensureRuntimeObservers(").before("private fun releaseRuntimeObservers()")
        val releaseObserversBody = painter.after("private fun releaseRuntimeObservers()").before("private fun onPressureNotification(")
        val updateTabsBody = painter.after("fun updateTabs(").before("fun layout():")
        val dockLayoutBody = painter.after("private fun computeDockLayout(").before("private fun refreshDockLayout()")
        assertTrue("onViewAttachedToWindow must short-circuit when failed and reset dockInsetsSeen on re-attach",
            attachBody.contains("if (failed) return@guarded") && attachBody.contains("dockInsetsSeen = false"))
        assertTrue("ensureRuntimeObservers must guard failed and deduplicate TreeObserver global layout listeners",
            observersBody.contains("if (failed) return") &&
                observersBody.contains("removeOnGlobalLayoutListener(layoutChanged)") &&
                observersBody.contains("addOnGlobalLayoutListener(layoutChanged)"))
        assertTrue("releaseRuntimeObservers must close global layout lease on dispose", releaseObserversBody.contains("oldLayout?.close()"))
        assertTrue("updateTabs must return before clearing modifiers on width change when hasDynamicLayout is active",
            updateTabsBody.indexOf("if (api.hasDynamicLayout)") in 0 until updateTabsBody.indexOf("modifiers.values.forEach { it.clear() }"))
        assertTrue("computeDockLayout must latch dockInsetsSeen only when View layout is synced and clamp margin for >=1px width",
            dockLayoutBody.contains("layoutSynced") && dockLayoutBody.contains("1f / density") && dockLayoutBody.contains("coerceIn(0f, maxSafeMarginDp)"))

        val apiSrc = SourceContract.read("hook/hostui/chrome/HostComposeChromeApi.kt")
        assertTrue("HostComposeChromeApi.decorate must prefer measure-time dynamicLayout over static padding",
            apiSrc.after("fun decorate(").before("if (layer == HostChromeLayer.BOTTOM_OUTER)").contains("dynamicLayout != null -> dynamicLayout.wrap"))

        val dynamicSrc = SourceContract.read("hook/hostui/chrome/HostComposeDynamicDockLayout.kt")
        val planBody = dynamicSrc.after("private fun plan(").before("companion object")
        val placementBody = dynamicSrc.after("private fun safePlacement(").before("private fun safeScopeLayout(")
        assertTrue("Dynamic dock layout must clamp both bounded height and bottom margin to retain >=1px content",
            planBody.contains("(maxH - 1).coerceAtLeast(0)") && planBody.contains("coerceAtLeast(minContentH)"))
        assertTrue("Dynamic dock placement must isolate module exceptions inside runCatching + nativeCall",
            placementBody.contains("runCatching") && placementBody.contains("nativeCall") && placementBody.contains("painter.failure"))
        assertTrue("Dynamic dock layout must unwrap InvocationTargetException on reflection calls",
            dynamicSrc.contains("catch (failure: InvocationTargetException)") && dynamicSrc.contains("throw failure.targetException"))

        val clearanceSrc = SourceContract.read("hook/hostui/common/HostDockClearance.kt")
        assertTrue("HostDockClearanceReader must skip pre-layout origin/reserved deductions when layout is not synced",
            clearanceSrc.contains("isLayoutSynced(container, expectedWidthPx)"))
    }

    @Test
    fun `host system bar appearance reads and writes stay unified without hijacking legacy host windows`() {
        val contrast = SourceContract.read("hook/hostui/common/HostStatusBarContrast.kt")
        assertTrue(
            "HostSystemBarsAppearance must isolate API 30 WindowInsetsController calls",
            contrast.contains("@RequiresApi(Build.VERSION_CODES.R)") &&
                contrast.contains("private object Api30") &&
                contrast.contains("@DoNotInline")
        )
        assertTrue(
            "Api30 hot-path readAppearance must return primitive Int to avoid per-frame boxing",
            contrast.contains("fun readAppearance(view: View, decor: View?): Int")
        )
        assertTrue(
            "Per-decor controller latch must be centralized in a weak set with volatile fast path",
            contrast.contains("Collections.newSetFromMap(WeakHashMap())") &&
                contrast.contains("private var anyControllerLatched = false")
        )
        assertFalse(
            "Must never invoke setSystemBarsAppearance(0, 0) which latches PRIVATE_FLAG_APPEARANCE_CONTROLLED",
            contrast.contains("setSystemBarsAppearance(0, 0)")
        )
        val restoreBody = contrast.after("fun restore(view: View) {").before("originalLightStatus = HostSystemBarsAppearance.STATE_UNKNOWN")
        assertTrue(
            "restore must skip writing when original already equals current",
            restoreBody.contains("original != current")
        )

        val fusion = SourceContract.read("hook/hostui/top/HostTopFusionBinding.kt")
        val fusionContrast = fusion.after("band.updateDocking(dockingProgress, top)").before("return true")
        assertTrue(
            "Docked non-wallpaper home must leave status bar foreground to host (preserving pure colored themes and artwork)",
            fusionContrast.contains("if (wallpaper || dockingProgress < .5f)")
        )

        val opusChrome = SourceContract.read("hook/hostui/background/HostOpusChrome.kt")
        assertTrue(
            "HostOpusChrome must guard statusBarDecor WeakReference against per-frame reallocation",
            opusChrome.contains("if (statusBarDecor?.get() !== decor) statusBarDecor = WeakReference(decor)")
        )

        for (path in listOf(
            "hook/hostui/background/HostOpusChrome.kt",
            "hook/hostui/background/HostBackgroundPages.kt",
            "hook/hostui/background/HostBackgroundPageHooks.kt",
            "hook/hostui/overlays/HostCopyBubble.kt"
        )) {
            val src = SourceContract.read(path)
            assertTrue("$path must delegate host bar appearance to HostSystemBarsAppearance", src.contains("HostSystemBarsAppearance."))
            assertFalse("$path must not read raw systemBarsAppearance directly", src.contains("systemBarsAppearance"))
            assertFalse("$path must not call raw setSystemBarsAppearance directly", src.contains("setSystemBarsAppearance"))
        }

        // 9.21–9.23 首页 WindowPaneStyleComponent 异步覆写 5dp、开屏隐藏状态栏防重叠及家族化分层回归护栏。
        val recyclerAccess = SourceContract.read("hook/hostui/common/HostRecyclerAccess.kt")
        assertTrue(
            "HostRecyclerAccess must cache reflection handles via BoundedClassCache.forReflection",
            recyclerAccess.contains("BoundedClassCache.forReflection<RecyclerMethods>") &&
                recyclerAccess.contains("BoundedClassCache.forReflection<LayoutManagerMethods>") &&
                recyclerAccess.contains("BoundedClassCache.forReflection<SwipeRefreshMethods>")
        )
        assertTrue(
            "HostRecyclerAccess.anchorToTop must prefer scrollToPositionWithOffset before scrollToPosition fallback",
            recyclerAccess.after("fun anchorToTop").before("fun currentItemOf").let { body ->
                val withOffset = body.indexOf("scrollToPositionWithOffset")
                val plain = body.indexOf(".scrollToPosition?.invoke")
                withOffset in 0 until plain
            }
        )
        assertTrue(
            "HostRecyclerAccess.setProgressViewOffsetIfIdle must check isRefreshing before mutating spinner offset",
            recyclerAccess.after("fun setProgressViewOffsetIfIdle").let { body ->
                val check = body.indexOf("isRefreshing")
                val write = body.indexOf("setter.invoke")
                check in 0 until write
            }
        )

        val anchorGuard = SourceContract.read("hook/hostui/common/HostListTopAnchorGuard.kt")
        assertTrue(
            "HostListTopAnchorGuard must hold target weakly and pair with HostPreDrawCancelGuard",
            anchorGuard.contains("WeakReference(list)") && anchorGuard.contains("class HostPreDrawCancelGuard")
        )

        val topController = SourceContract.read("hook/hostui/top/HostTopBarFxController.kt")
        assertTrue(
            "resolveStatusBarInset must inspect getInsetsIgnoringVisibility(statusBars) for splash-hidden status bars",
            topController.after("private fun resolveStatusBarInset").before("internal fun selectStatusBarInset")
                .contains("getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())")
        )
        assertTrue(
            "materialPreDraw must keep guarding list paddingTop with churn circuit breaker even when fusion is null",
            topController.after("val materialPreDraw =").before("var materialObserver").let { body ->
                body.contains("if (fusion == null && topBarDock.isShown)") &&
                    body.contains("fallbackCancelGuard.record(") &&
                    body.contains("fallbackAnchorGuard.step(list)")
            }
        )
        assertTrue(
            "sanitizeRunnable must lazily attach fusion before configureOverlayConstraints and sync live statusBarInset",
            topController.after("val sanitizeRunnable =").before("val requestSanitization =").let { body ->
                val attachIdx = body.indexOf("attachFusionIfReady(")
                val frontIdx = body.indexOf("configureOverlayConstraints(")
                attachIdx in 0 until frontIdx && body.contains("fusion?.updateMetrics(currentTopPadding, currentDensity, resolveStatusBarInset(root))")
            }
        )
        assertTrue(
            "applyScrollPadding must protect active SwipeRefreshLayout spinner via setProgressViewOffsetIfIdle",
            topController.after("internal fun applyScrollPadding").before("private fun setupViewPagerPageChangeListener")
                .contains("HostRecyclerAccess.setProgressViewOffsetIfIdle(")
        )
        assertTrue(
            "setupViewPagerPageChangeListener must also observe ViewPager2 strip layout changes",
            topController.after("private fun setupViewPagerPageChangeListener").before("internal fun createPageChangeProxyHandler")
                .contains("HostRecyclerAccess.isViewPager2(viewPager)")
        )

        val pageActions = SourceContract.read("hook/hostui/top/HostTopIslandPageActions.kt")
        assertTrue(
            "HostTopIslandPageActions.visibleList must bypass Content allocation on 120Hz hot path",
            pageActions.after("fun visibleList()").before("fun state()").contains("findVisibleList(")
        )
        assertTrue(
            "HostTopIslandPageActions must filter horizontal RecyclerViews and descend into ViewPager2 strip via HostRecyclerAccess",
            pageActions.after("private fun findVisibleList").before("private fun findVisibleRefresh").let { body ->
                body.contains("HostRecyclerAccess.isVerticalRecyclerView") &&
                    body.contains("visiblePageInStrip(")
            }
        )
        assertFalse(
            "HostTopIslandPageActions must not keep a duplicate ConcurrentHashMap type cache",
            pageActions.contains("ConcurrentHashMap")
        )

        val listPosition = SourceContract.read("hook/hostui/top/HostTopListPosition.kt")
        assertTrue(
            "HostTopListPosition must hold host View weakly and read live LayoutManager via HostRecyclerAccess",
            listPosition.contains("WeakReference(view)") &&
                listPosition.contains("HostRecyclerAccess.layoutManagerOf(currentView)")
        )
        assertFalse(
            "HostTopListPosition must not pin a stale LayoutManager instance across dynamic swaps",
            listPosition.contains("layoutManagerRef")
        )

        val statusFusion = SourceContract.read("hook/hostui/top/HostTopStatusFusion.kt")
        assertTrue(
            "HostTopStatusFusionView must support live statusBarInset updates across fullscreen/split-screen switches",
            statusFusion.contains("fun updateStatusBarInset(")
        )

        assertTrue(
            "HostTopFusionBinding must guard pre-draw cancels with HostPreDrawCancelGuard, HostListTopAnchorGuard and HostSwipeRefreshGuard",
            fusion.after("fun sync()").before("band.updateDocking(dockingProgress, top)").let { body ->
                body.contains("cancelGuard.record(") &&
                    body.contains("anchorGuard.stepWithObservedEdge(") &&
                    body.contains("refreshGuard.sync(") &&
                    body.contains("pageActions.refreshFor(list)")
            } && fusion.after("fun updateMetrics").before("fun refreshMaterial").contains("band.updateStatusBarInset(")
        )
        assertTrue(
            "HostTopBarFxController must reconcile SwipeRefreshLayout offsets via shared HostSwipeRefreshOffsetTracker and guard no-fusion fallback",
            topController.after("internal fun alignSwipeRefresh").before("private fun setupViewPagerPageChangeListener").let { body ->
                body.contains("HostRecyclerAccess.readProgressViewOffsetsPacked(view)") &&
                    body.contains("refreshOffsetTracker.planShiftPacked(") &&
                    body.contains("HostRecyclerAccess.setProgressViewOffsetIfIdle(")
            } && topController.after("val materialPreDraw =").before("var materialObserver")
                .contains("fallbackRefreshGuard.sync(")
        )

        val khomeFloat = SourceContract.read("hook/hostui/chrome/HostKhomeTopFloat.kt")
        assertFalse(
            "chrome/HostKhomeTopFloat must depend on common/, never sideways on top/",
            khomeFloat.contains("hook.hostui.top.")
        )
        assertTrue(
            "HostKhomeTopFloat must detect host padding and SwipeRefresh offset drift in pre-draw and share common anchor/refresh primitives",
            khomeFloat.contains("hasPaddingDrift()") &&
                khomeFloat.contains("hasRefreshDrift(") &&
                khomeFloat.contains("HostSwipeRefreshOffsetPolicy::reconcileBase") &&
                khomeFloat.contains("HostRecyclerAccess.anchorToTop(list)") &&
                khomeFloat.contains("HostListTopAnchorGuard")
        )
    }
}

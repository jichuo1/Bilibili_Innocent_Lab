// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import sun.misc.Unsafe

class FeedAutoRefreshGuardTest {

    // 9.23 形态假宿主类
    enum class FakePegasusFlush {
        AUTO_BACK_FROM_BACKGROUND,
        AUTO_BACK_FROM_OTHER_PAGE,
        AUTO_BACK_FROM_BEHAVIOR,
        AUTO_FUTURE_VARIANT,
        PULL_DOWN,
        PULL_UP,
        TAB_CLICK,
        TAB_DOUBLE_CLICK,
        TOP_REFRESH_BUTTON_CLICK,
        BOTTOM_REFRESH_BUTTON_CLICK,
        NORMAL,
        LOGIN_CHANGE,
        SWITCH_STYLE,
        FLUSH_ON_BACK_PRESS
    }

    class FakeAutoRefreshComponent {
        fun triggerAuto(flush: FakePegasusFlush) = Unit
        fun unrelated(value: String) = Unit
    }

    class AmbiguousAutoRefreshComponent {
        fun firstAuto(flush: FakePegasusFlush) = Unit
        fun secondAuto(flush: FakePegasusFlush) = Unit
    }

    object FakePegasusDdConfig {
        @JvmStatic fun getEnableFoldKeepNotRefresh(): Boolean = false
        @JvmStatic fun getEnableKeepFeedsOnWideColumnSwitch(): Boolean = false
    }

    class FakeWindowSizeClass

    class FakeWindowPaneStyleComponent {
        fun applyLayout(size: FakeWindowSizeClass, refreshOnChange: Boolean) = Unit
    }

    class FakeHotPageConfig {
        fun hitAutoRefresh(): Boolean = true
    }

    class FakeLiveHomeFeedPage {
        fun needAutoRefresh(): Boolean = true
    }

    class FakeLiveAreaPage {
        fun needAutoRefresh(): Boolean = true
    }

    enum class FakeFlag { FLAG_HIDDEN, FLAG_LIFECYCLE }

    class FakeLiveHomeFragment {
        fun onFragmentShow(flag: FakeFlag) = Unit
    }

    object FakeLiveTemporaryParams {
        @JvmStatic fun getExitHomeRefresh(): Int = 0
    }

    class FakeAdapter(var count: Int) {
        fun getItemCount(): Int = count
    }

    class FakeRecyclerView : View(null) {
        private var currentAdapter: FakeAdapter? = null
        fun attachAdapter(adapter: FakeAdapter?) {
            currentAdapter = adapter
        }
        fun getAdapter(): FakeAdapter? = currentAdapter
    }

    open class FakeBaseFragment(private val rootView: View?) {
        fun getView(): View? = rootView
    }

    class FakeDynamicHomeTabFragment(rootView: View?) : FakeBaseFragment(rootView) {
        fun onFragmentShow(flag: FakeFlag) = Unit
        fun onRefresh() = Unit
    }

    private fun allocateFakeRecycler(itemCount: Int): FakeRecyclerView {
        val unsafeField = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null) as Unsafe
        val rv = unsafe.allocateInstance(FakeRecyclerView::class.java) as FakeRecyclerView
        rv.attachAdapter(FakeAdapter(itemCount))
        return rv
    }

    private fun fakeNames(
        autoRefreshComponent: String = FakeAutoRefreshComponent::class.java.name,
        pegasusDdConfig: String = FakePegasusDdConfig::class.java.name,
        windowPaneStyleComponent: String = FakeWindowPaneStyleComponent::class.java.name,
        liveTemporaryParams: String = FakeLiveTemporaryParams::class.java.name
    ) = FeedAutoRefreshGuardFeatureInstaller.HostNames(
        autoRefreshComponent = autoRefreshComponent,
        pegasusFlush = FakePegasusFlush::class.java.name,
        pegasusDdConfig = pegasusDdConfig,
        windowPaneStyleComponent = windowPaneStyleComponent,
        windowSizeClass = FakeWindowSizeClass::class.java.name,
        hotPageConfig = FakeHotPageConfig::class.java.name,
        liveHomeFeedPage = FakeLiveHomeFeedPage::class.java.name,
        liveAreaPage = FakeLiveAreaPage::class.java.name,
        liveHomeFragment = FakeLiveHomeFragment::class.java.name,
        liveTemporaryParams = liveTemporaryParams,
        dynamicHomeTabFragment = FakeDynamicHomeTabFragment::class.java.name,
        mixinFlag = FakeFlag::class.java.name,
        recyclerView = FakeRecyclerView::class.java.name
    )

    private fun env(
        registrar: HookRegistrar = PlayerPortTestRegistrar(),
        process: String = "tv.danmaku.bili",
        loader: ClassLoader? = javaClass.classLoader,
        statuses: MutableList<Pair<String, String>> = mutableListOf(),
        stages: MutableList<FeatureRuntimeStage> = mutableListOf(),
        capabilities: MutableList<Pair<String, FeatureInstallResult>> = mutableListOf()
    ) = HookEnvironment(
        processName = process,
        classLoader = loader,
        hookPoints = HookPointRegistry(loader),
        registrar = registrar,
        logInfo = { _, _ -> },
        logError = { _, _ -> },
        reportStatus = { k, v -> statuses += k to v },
        runtimeEvidence = { _, stage, _ -> stages += stage },
        capabilityEvidence = { id, res -> capabilities += id to res }
    )

    @Test
    fun `policy intercepts only non-manual auto refreshes and preserves manual refreshes`() {
        assertTrue(FeedAutoRefreshGuardPolicy.isAutoRefreshFlushName("AUTO_BACK_FROM_BACKGROUND"))
        assertTrue(FeedAutoRefreshGuardPolicy.isAutoRefreshFlushName("AUTO_BACK_FROM_OTHER_PAGE"))
        assertTrue(FeedAutoRefreshGuardPolicy.isAutoRefreshFlushName("AUTO_BACK_FROM_BEHAVIOR"))
        assertTrue(FeedAutoRefreshGuardPolicy.isAutoRefreshFlushName("AUTO_FUTURE_TRIGGER"))

        for (manual in listOf(
            null, "", "PULL_DOWN", "PULL_UP", "TAB_CLICK", "TAB_CLICK_WITH_OFFSET",
            "TAB_DOUBLE_CLICK", "TOP_REFRESH_BUTTON_CLICK", "BOTTOM_REFRESH_BUTTON_CLICK",
            "NORMAL", "LOGIN_CHANGE", "SWITCH_STYLE", "VIDEO_MODE_CHANGE", "FLUSH_ON_BACK_PRESS"
        )) {
            assertFalse("Must never suppress manual/required flush: $manual",
                FeedAutoRefreshGuardPolicy.isAutoRefreshFlushName(manual))
        }

        assertFalse(FeedAutoRefreshGuardPolicy.shouldSuppressDynamicShowRefresh(inFragmentShow = false, hasLoadedItems = true))
        assertFalse(FeedAutoRefreshGuardPolicy.shouldSuppressDynamicShowRefresh(inFragmentShow = true, hasLoadedItems = false))
        assertTrue(FeedAutoRefreshGuardPolicy.shouldSuppressDynamicShowRefresh(inFragmentShow = true, hasLoadedItems = true))

        assertTrue(FeedAutoRefreshGuardPolicy.shouldSuppressWindowPaneRefresh(true))
        assertFalse(FeedAutoRefreshGuardPolicy.shouldSuppressWindowPaneRefresh(false))

        assertFalse(FeedAutoRefreshGuardPolicy.shouldSuppressLiveShowRefresh(0))
        assertTrue(FeedAutoRefreshGuardPolicy.shouldSuppressLiveShowRefresh(1))

        assertFalse(FeedAutoRefreshGuardPolicy.CoverageSummary(5, 0, 0).hasCoverage)
        assertTrue(FeedAutoRefreshGuardPolicy.CoverageSummary(5, 3, 5).hasCoverage)
        assertFalse(FeedAutoRefreshGuardPolicy.CoverageSummary(5, 3, 5).complete)
        assertTrue(FeedAutoRefreshGuardPolicy.CoverageSummary(4, 4, 6).complete)
    }

    @Test
    fun `installer skips disabled, non-main process, missing loader, and missing host points`() {
        val unusable = object : ClassLoader() {
            override fun loadClass(name: String): Class<*> = throw AssertionError("Must not load $name")
        }
        assertEquals(
            FeatureInstallResult.Skipped("disabled"),
            FeedAutoRefreshGuardFeatureInstaller(enabled = false).install(env(loader = unusable))
        )
        assertEquals(
            FeatureInstallResult.Skipped("non-main-process"),
            FeedAutoRefreshGuardFeatureInstaller(enabled = true).install(env(process = "tv.danmaku.bili:push", loader = unusable))
        )
        assertEquals(
            FeatureInstallResult.Skipped("missing-class-loader"),
            FeedAutoRefreshGuardFeatureInstaller(enabled = true).install(env(loader = null))
        )

        val missingNames = FeedAutoRefreshGuardFeatureInstaller.HostNames(
            autoRefreshComponent = "no.such.AutoRefresh",
            pegasusDdConfig = "no.such.DDConfig",
            windowPaneStyleComponent = "no.such.WindowPane",
            hotPageConfig = "no.such.HotConfig",
            liveHomeFeedPage = "no.such.LivePage",
            liveAreaPage = "no.such.AreaPage",
            liveHomeFragment = "no.such.LiveFrag",
            liveTemporaryParams = "no.such.LiveParams",
            dynamicHomeTabFragment = "no.such.DynFrag"
        )
        assertEquals(
            FeatureInstallResult.Skipped("missing-feed-refresh-points"),
            FeedAutoRefreshGuardFeatureInstaller(enabled = true, names = missingNames).install(env())
        )
    }

    @Test
    fun `full 9_23 host hooks suppress non-manual refreshes while preserving manual and empty loads`() {
        val registrar = PlayerPortTestRegistrar()
        val stages = mutableListOf<FeatureRuntimeStage>()
        val capabilities = mutableListOf<Pair<String, FeatureInstallResult>>()
        val installer = FeedAutoRefreshGuardFeatureInstaller(enabled = true, names = fakeNames())

        val result = installer.install(env(registrar = registrar, stages = stages, capabilities = capabilities))
        assertEquals(FeatureInstallResult.Installed(hookCount = 11, complete = true), result)
        assertEquals(listOf(FeedAutoRefreshGuardFeatureInstaller.ID to result), capabilities)
        assertTrue(FeatureRuntimeStage.ADAPTED in stages)

        // 幂等校验：二次安装不重复登记 Hook
        assertEquals(FeatureInstallResult.Skipped("already-registered"), installer.install(env(registrar = registrar)))

        // 1. 首页自动刷新拦截 + 手动下拉放行
        var pegasusOriginalCalled = 0
        registrar.invoke(
            FeedAutoRefreshGuardFeatureInstaller.HOOK_PEGASUS_AUTO,
            FakeAutoRefreshComponent(),
            arrayOf(FakePegasusFlush.AUTO_BACK_FROM_BACKGROUND)
        ) { pegasusOriginalCalled++; null }
        assertEquals(0, pegasusOriginalCalled)

        registrar.invoke(
            FeedAutoRefreshGuardFeatureInstaller.HOOK_PEGASUS_AUTO,
            FakeAutoRefreshComponent(),
            arrayOf(FakePegasusFlush.PULL_DOWN)
        ) { pegasusOriginalCalled++; null }
        assertEquals(1, pegasusOriginalCalled)

        // 2. 平板/折叠屏窗口重排保流
        assertEquals(true, registrar.invoke(FeedAutoRefreshGuardFeatureInstaller.HOOK_PEGASUS_FOLD_KEEP) { false })
        assertEquals(true, registrar.invoke(FeedAutoRefreshGuardFeatureInstaller.HOOK_PEGASUS_WIDE_KEEP) { false })

        var passedRefreshFlag: Boolean? = null
        registrar.invoke(
            FeedAutoRefreshGuardFeatureInstaller.HOOK_PEGASUS_WINDOW_PANE,
            FakeWindowPaneStyleComponent(),
            arrayOf(FakeWindowSizeClass(), true)
        ) { args -> passedRefreshFlag = args[1] as Boolean; null }
        assertEquals(false, passedRefreshFlag)

        // 3. 热门自动刷新 -> false
        assertEquals(false, registrar.invoke(FeedAutoRefreshGuardFeatureInstaller.HOOK_HOT_AUTO, FakeHotPageConfig()) { true })

        // 4. 直播首页自动刷新 + onFragmentShow 作用域内退出刷新抑制
        assertEquals(false, registrar.invoke(FeedAutoRefreshGuardFeatureInstaller.HOOK_LIVE_HOME_AUTO, FakeLiveHomeFeedPage()) { true })
        assertEquals(false, registrar.invoke(FeedAutoRefreshGuardFeatureInstaller.HOOK_LIVE_AREA_AUTO, FakeLiveAreaPage()) { true })

        // 作用域外保持原值 0
        assertEquals(0, registrar.invoke(FeedAutoRefreshGuardFeatureInstaller.HOOK_LIVE_EXIT_REFRESH) { 0 })
        var exitValueInsideShow = -1
        registrar.invoke(
            FeedAutoRefreshGuardFeatureInstaller.HOOK_LIVE_SHOW_SCOPE,
            FakeLiveHomeFragment(),
            arrayOf(FakeFlag.FLAG_HIDDEN)
        ) {
            exitValueInsideShow = registrar.invoke(FeedAutoRefreshGuardFeatureInstaller.HOOK_LIVE_EXIT_REFRESH) { 0 } as Int
            null
        }
        assertEquals(FeedAutoRefreshGuardPolicy.LIVE_EXIT_HOME_SKIP_REFRESH, exitValueInsideShow)
        // 退出 onFragmentShow 后立刻恢复原值 0
        assertEquals(0, registrar.invoke(FeedAutoRefreshGuardFeatureInstaller.HOOK_LIVE_EXIT_REFRESH) { 0 })

        // 5. 动态首页：有内容且在 onFragmentShow 中时拦截；空列表或手动刷新放行
        val loadedFragment = FakeDynamicHomeTabFragment(allocateFakeRecycler(itemCount = 12))
        var dynRefreshRuns = 0
        // 5a. 手动下拉刷新（不在 onFragmentShow 内）-> 必须放行
        registrar.invoke(FeedAutoRefreshGuardFeatureInstaller.HOOK_DYNAMIC_REFRESH, loadedFragment) { dynRefreshRuns++; null }
        assertEquals(1, dynRefreshRuns)

        // 5b. 切回动态触发 onFragmentShow -> 已加载内容，必须拦截
        registrar.invoke(
            FeedAutoRefreshGuardFeatureInstaller.HOOK_DYNAMIC_SHOW_SCOPE,
            loadedFragment,
            arrayOf(FakeFlag.FLAG_HIDDEN)
        ) {
            registrar.invoke(FeedAutoRefreshGuardFeatureInstaller.HOOK_DYNAMIC_REFRESH, loadedFragment) { dynRefreshRuns++; null }
            null
        }
        assertEquals(1, dynRefreshRuns)

        // 5c. 冷启动空列表（itemCount == 0）在 onFragmentShow 内 -> 必须放行首刷
        val emptyFragment = FakeDynamicHomeTabFragment(allocateFakeRecycler(itemCount = 0))
        registrar.invoke(
            FeedAutoRefreshGuardFeatureInstaller.HOOK_DYNAMIC_SHOW_SCOPE,
            emptyFragment,
            arrayOf(FakeFlag.FLAG_HIDDEN)
        ) {
            registrar.invoke(FeedAutoRefreshGuardFeatureInstaller.HOOK_DYNAMIC_REFRESH, emptyFragment) { dynRefreshRuns++; null }
            null
        }
        assertEquals(2, dynRefreshRuns)

        // 5d. onFragmentShow 抛异常后栈必须平衡，后续手动刷新仍正常放行
        runCatching {
            registrar.invoke(
                FeedAutoRefreshGuardFeatureInstaller.HOOK_DYNAMIC_SHOW_SCOPE,
                loadedFragment,
                arrayOf(FakeFlag.FLAG_HIDDEN)
            ) { throw IllegalStateException("boom") }
        }
        registrar.invoke(FeedAutoRefreshGuardFeatureInstaller.HOOK_DYNAMIC_REFRESH, loadedFragment) { dynRefreshRuns++; null }
        assertEquals(3, dynRefreshRuns)

        assertTrue(FeatureRuntimeStage.OBSERVED in stages)
        assertTrue(FeatureRuntimeStage.APPLIED in stages)
    }

    @Test
    fun `legacy 8_90 host without window pane still reports complete coverage while ambiguous auto refresh degrades to partial`() {
        val legacyRegistrar = PlayerPortTestRegistrar()
        val legacyNames = fakeNames(
            pegasusDdConfig = "no.such.DDConfig",
            windowPaneStyleComponent = "no.such.WindowPane",
            liveTemporaryParams = "no.such.LiveParams"
        )
        val legacyResult = FeedAutoRefreshGuardFeatureInstaller(enabled = true, names = legacyNames)
            .install(env(registrar = legacyRegistrar))
        assertEquals(FeatureInstallResult.Installed(hookCount = 6, complete = true), legacyResult)
        assertNull(legacyRegistrar.hooks[FeedAutoRefreshGuardFeatureInstaller.HOOK_PEGASUS_WINDOW_PANE])

        // AutoRefreshComponent 出现多个同签名候选时拒绝盲选，并把失败单元留在分母里上报 partial
        val ambiguousRegistrar = PlayerPortTestRegistrar()
        val ambiguousNames = fakeNames(autoRefreshComponent = AmbiguousAutoRefreshComponent::class.java.name)
        val ambiguousResult = FeedAutoRefreshGuardFeatureInstaller(enabled = true, names = ambiguousNames)
            .install(env(registrar = ambiguousRegistrar))
        assertEquals(FeatureInstallResult.Installed(hookCount = 10, complete = false), ambiguousResult)
        assertNull(ambiguousRegistrar.hooks[FeedAutoRefreshGuardFeatureInstaller.HOOK_PEGASUS_AUTO])
    }

    object EmptyPegasusDdConfig906

    class FakeLayoutManager(private val vertical: Boolean) {
        fun canScrollVertically(): Boolean = vertical
    }

    class FakeOrientedRecyclerView : View(null) {
        private var currentAdapter: FakeAdapter? = null
        private var currentLm: FakeLayoutManager? = null
        fun configure(adapter: FakeAdapter?, vertical: Boolean) {
            currentAdapter = adapter
            currentLm = FakeLayoutManager(vertical)
        }
        fun getAdapter(): FakeAdapter? = currentAdapter
        fun getLayoutManager(): FakeLayoutManager? = currentLm
    }

    private fun allocateOrientedRecycler(itemCount: Int, vertical: Boolean): FakeOrientedRecyclerView {
        val unsafeField = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null) as Unsafe
        val rv = unsafe.allocateInstance(FakeOrientedRecyclerView::class.java) as FakeOrientedRecyclerView
        rv.configure(FakeAdapter(itemCount), vertical)
        return rv
    }

    @Test
    fun `horizontal up bar recycler does not block cold start and empty 9_06 dd config keeps coverage complete`() {
        val registrar = PlayerPortTestRegistrar()
        val names906 = fakeNames(
            pegasusDdConfig = EmptyPegasusDdConfig906::class.java.name,
            windowPaneStyleComponent = "no.such.WindowPane"
        ).copy(recyclerView = FakeOrientedRecyclerView::class.java.name)
        val result = FeedAutoRefreshGuardFeatureInstaller(enabled = true, names = names906)
            .install(env(registrar = registrar))
        // 9.06–9.12 仅有空壳 PegasusDDConfigKt 时不计入 Unit 2 分母，4/4 完整覆盖。
        assertEquals(FeatureInstallResult.Installed(hookCount = 8, complete = true), result)

        // 横向 UP 头像条（canScrollVertically == false）虽有 12 项，但非主动态流，冷启必须放行首刷。
        var refreshRuns = 0
        val horizontalHeaderOnly = FakeDynamicHomeTabFragment(allocateOrientedRecycler(itemCount = 12, vertical = false))
        registrar.invoke(
            FeedAutoRefreshGuardFeatureInstaller.HOOK_DYNAMIC_SHOW_SCOPE,
            horizontalHeaderOnly,
            arrayOf(FakeFlag.FLAG_HIDDEN)
        ) {
            registrar.invoke(FeedAutoRefreshGuardFeatureInstaller.HOOK_DYNAMIC_REFRESH, horizontalHeaderOnly) {
                refreshRuns++; null
            }
            null
        }
        assertEquals(1, refreshRuns)

        // 纵向主动态流（canScrollVertically == true）已有加载内容时正常拦截自动刷新。
        val verticalFeedLoaded = FakeDynamicHomeTabFragment(allocateOrientedRecycler(itemCount = 5, vertical = true))
        registrar.invoke(
            FeedAutoRefreshGuardFeatureInstaller.HOOK_DYNAMIC_SHOW_SCOPE,
            verticalFeedLoaded,
            arrayOf(FakeFlag.FLAG_HIDDEN)
        ) {
            registrar.invoke(FeedAutoRefreshGuardFeatureInstaller.HOOK_DYNAMIC_REFRESH, verticalFeedLoaded) {
                refreshRuns++; null
            }
            null
        }
        assertEquals(1, refreshRuns)
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.view.View
import android.view.ViewGroup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Method
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 阻止首页与动态推荐流在非手动条件下自动刷新（Issue #48）。
 *
 * 覆盖 5 个独立家族单元（8.90.2–9.23.0 实证），全链路零字节码扫描、零热路径磁盘/网络、零强持有 View：
 * 1. 首页推荐自动刷新：`AutoRefreshComponent` 唯一 `(PegasusFlush) -> Unit` 入口，拦截后台返回/切页超时/行为自动刷新；
 * 2. 首页推荐窗口/平板/折叠屏重排保流：`PegasusDDConfigKt` 开关 + `WindowPaneStyleComponent` 唯一
 *    `(WindowSizeClass, Boolean) -> Unit` 入口（将 `refreshOnChange` 置 `false`，保留列数/间距重排但跳过清流重拉）；
 * 3. 热门页自动刷新：`HotPageConfig.hitAutoRefresh() -> false`；
 * 4. 直播首页自动刷新：`BiliLiveHomeFeedPage/BiliLiveAreaPage.needAutoRefresh() -> false`，
 *    并在 `LiveHomeFragment.onFragmentShow` 调用栈内短路 `LiveTemporaryParams.getExitHomeRefresh() -> 1`；
 * 5. 动态首页切回/气泡召回自动刷新：追踪 `DynamicHomeTabFragment.onFragmentShow` 同步调用栈，
 *    仅在列表已有加载内容时跳过 `onRefresh()`，完整保留空列表首刷、下拉刷新与标签主动刷新。
 */
internal class FeedAutoRefreshGuardFeatureInstaller(
    private val enabled: Boolean,
    private val names: HostNames = HostNames()
) : FeatureInstaller {

    override val id: String = ID
    override val capabilityIds: List<String> get() = if (enabled) listOf(ID) else emptyList()

    private val registrationStarted = AtomicBoolean(false)

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader ?: run {
            environment.reportStatus(CHANNEL_STATUS, "missing-class-loader")
            return FeatureInstallResult.Skipped("missing-class-loader")
        }
        if (!registrationStarted.compareAndSet(false, true)) {
            return FeatureInstallResult.Skipped("already-registered")
        }

        val observed = AtomicBoolean(false)
        val applied = AtomicBoolean(false)
        fun markApplied() {
            if (!observed.get() && observed.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
            }
            if (!applied.get() && applied.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
            }
        }

        var applicableUnits = 0
        var installedUnits = 0
        var totalHooks = 0

        // 1. 首页推荐：后台返回 / 切页超时 / 行为自动刷新
        applicableUnits++
        val pegasusAutoHooks = installPegasusAutoRefresh(loader, environment, ::markApplied)
        if (pegasusAutoHooks > 0) {
            installedUnits++
            totalHooks += pegasusAutoHooks
        }

        // 2. 首页推荐：平板 / 折叠屏 / 自由窗口尺寸变化保流（仅在宿主存在真实可挂入口时计入分母，
        //    避免 9.06–9.12 仅有 PegasusDDConfigKt 壳类但尚无保流开关方法时导致永久 partial）
        val ddConfigForFamily = KavaMemberLookup.classOrNull(loader, names.pegasusDdConfig)
        val hasDdKeepToggle = ddConfigForFamily != null && (
            KavaMemberLookup.methodOrNull(ddConfigForFamily, "getEnableFoldKeepNotRefresh")
                ?.takeIf { it.isStatic && it.returnType == Boolean::class.javaPrimitiveType } != null ||
                KavaMemberLookup.methodOrNull(ddConfigForFamily, "getEnableKeepFeedsOnWideColumnSwitch")
                    ?.takeIf { it.isStatic && it.returnType == Boolean::class.javaPrimitiveType } != null
            )
        val hasWindowPaneFamily =
            hasDdKeepToggle ||
                KavaMemberLookup.classOrNull(loader, names.windowPaneStyleComponent) != null
        if (hasWindowPaneFamily) {
            applicableUnits++
            val windowHooks = installPegasusWindowResizeKeep(loader, environment, ::markApplied)
            if (windowHooks > 0) {
                installedUnits++
                totalHooks += windowHooks
            }
        }

        // 3. 热门页自动刷新
        applicableUnits++
        val hotHooks = installHotAutoRefresh(loader, environment, ::markApplied)
        if (hotHooks > 0) {
            installedUnits++
            totalHooks += hotHooks
        }

        // 4. 直播首页自动刷新
        applicableUnits++
        val liveHooks = installLiveAutoRefresh(loader, environment, ::markApplied)
        if (liveHooks > 0) {
            installedUnits++
            totalHooks += liveHooks
        }

        // 5. 动态首页切回 / 气泡召回自动刷新
        applicableUnits++
        val dynamicHooks = installDynamicShowRefresh(loader, environment, ::markApplied)
        if (dynamicHooks > 0) {
            installedUnits++
            totalHooks += dynamicHooks
        }

        val coverage = FeedAutoRefreshGuardPolicy.CoverageSummary(
            applicableUnits = applicableUnits,
            installedUnits = installedUnits,
            hookCount = totalHooks
        )
        if (!coverage.hasCoverage) {
            environment.reportStatus(CHANNEL_STATUS, "missing-feed-refresh-points")
            environment.logError(
                "feed_auto_refresh_guard_missing",
                "[BIL] 禁止自动刷新未找到任何可挂接入口 (applicable=$applicableUnits)"
            )
            return FeatureInstallResult.Skipped("missing-feed-refresh-points")
        }

        val installResult = FeatureInstallResult.Installed(
            hookCount = coverage.hookCount,
            complete = coverage.complete
        )
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        environment.reportCapability(ID, installResult)
        environment.reportStatus(
            CHANNEL_STATUS,
            if (coverage.complete) "installed" else "partial:$installedUnits/$applicableUnits"
        )
        environment.logInfo(
            "feed_auto_refresh_guard_ok",
            "[BIL] 禁止自动刷新已安装 (units=$installedUnits/$applicableUnits, hooks=$totalHooks)"
        )
        return installResult
    }

    private fun installPegasusAutoRefresh(
        loader: ClassLoader,
        environment: HookEnvironment,
        markApplied: () -> Unit
    ): Int {
        val componentClass = KavaMemberLookup.classOrNull(loader, names.autoRefreshComponent) ?: return 0
        val flushClass = KavaMemberLookup.classOrNull(loader, names.pegasusFlush) ?: return 0
        val trigger = findUniqueInstanceVoidMethod(componentClass, flushClass) ?: return 0
        return runCatching {
            environment.registrar.exact(HOOK_PEGASUS_AUTO, componentClass, trigger.name, flushClass) {
                before {
                    val flushName = (argOrNull(0) as? Enum<*>)?.name
                    if (!FeedAutoRefreshGuardPolicy.isAutoRefreshFlushName(flushName)) return@before
                    result = null
                    markApplied()
                }
            }
            1
        }.onFailure { failure ->
            environment.logError("feed_auto_refresh_pegasus_failed", "[BIL] 首页自动刷新拦截注册失败: $failure")
        }.getOrDefault(0)
    }

    private fun installPegasusWindowResizeKeep(
        loader: ClassLoader,
        environment: HookEnvironment,
        markApplied: () -> Unit
    ): Int {
        var hooks = 0
        val ddConfigClass = KavaMemberLookup.classOrNull(loader, names.pegasusDdConfig)
        if (ddConfigClass != null) {
            val foldGetter = KavaMemberLookup.methodOrNull(ddConfigClass, "getEnableFoldKeepNotRefresh")
                ?.takeIf { it.isStatic && it.returnType == Boolean::class.javaPrimitiveType }
            if (foldGetter != null) {
                runCatching {
                    environment.registrar.exact(HOOK_PEGASUS_FOLD_KEEP, ddConfigClass, foldGetter.name) {
                        before {
                            result = true
                            markApplied()
                        }
                    }
                    hooks++
                }.onFailure { failure ->
                    environment.logError("feed_auto_refresh_fold_keep_failed", "[BIL] 折叠保流开关注册失败: $failure")
                }
            }
            val wideGetter = KavaMemberLookup.methodOrNull(ddConfigClass, "getEnableKeepFeedsOnWideColumnSwitch")
                ?.takeIf { it.isStatic && it.returnType == Boolean::class.javaPrimitiveType }
            if (wideGetter != null) {
                runCatching {
                    environment.registrar.exact(HOOK_PEGASUS_WIDE_KEEP, ddConfigClass, wideGetter.name) {
                        before {
                            result = true
                            markApplied()
                        }
                    }
                    hooks++
                }.onFailure { failure ->
                    environment.logError("feed_auto_refresh_wide_keep_failed", "[BIL] 宽屏切列保流开关注册失败: $failure")
                }
            }
        }

        val paneClass = KavaMemberLookup.classOrNull(loader, names.windowPaneStyleComponent)
        val sizeClass = KavaMemberLookup.classOrNull(loader, names.windowSizeClass)
        val applyMethod = if (paneClass != null && sizeClass != null) {
            findUniqueInstanceVoidMethod(paneClass, sizeClass, Boolean::class.javaPrimitiveType!!)
        } else {
            null
        }
        if (paneClass != null && sizeClass != null && applyMethod != null) {
            runCatching {
                environment.registrar.exact(
                    HOOK_PEGASUS_WINDOW_PANE,
                    paneClass,
                    applyMethod.name,
                    sizeClass,
                    Boolean::class.javaPrimitiveType!!
                ) {
                    before {
                        val refreshOnChange = argOrNull(1) as? Boolean ?: return@before
                        if (!FeedAutoRefreshGuardPolicy.shouldSuppressWindowPaneRefresh(refreshOnChange)) return@before
                        setArg(1, false)
                        markApplied()
                    }
                }
                hooks++
            }.onFailure { failure ->
                environment.logError("feed_auto_refresh_window_pane_failed", "[BIL] 窗口重排保流注册失败: $failure")
            }
        }
        return hooks
    }

    private fun installHotAutoRefresh(
        loader: ClassLoader,
        environment: HookEnvironment,
        markApplied: () -> Unit
    ): Int {
        val configClass = KavaMemberLookup.classOrNull(loader, names.hotPageConfig) ?: return 0
        val method = KavaMemberLookup.methodOrNull(configClass, "hitAutoRefresh")
            ?.takeIf { !it.isStatic && it.returnType == Boolean::class.javaPrimitiveType }
            ?: return 0
        return runCatching {
            environment.registrar.exact(HOOK_HOT_AUTO, configClass, method.name) {
                before {
                    result = false
                    markApplied()
                }
            }
            1
        }.onFailure { failure ->
            environment.logError("feed_auto_refresh_hot_failed", "[BIL] 热门自动刷新拦截注册失败: $failure")
        }.getOrDefault(0)
    }

    private fun installLiveAutoRefresh(
        loader: ClassLoader,
        environment: HookEnvironment,
        markApplied: () -> Unit
    ): Int {
        var hooks = 0
        val homePageClass = KavaMemberLookup.classOrNull(loader, names.liveHomeFeedPage)
        val homeNeed = homePageClass?.let { KavaMemberLookup.methodOrNull(it, "needAutoRefresh") }
            ?.takeIf { !it.isStatic && it.returnType == Boolean::class.javaPrimitiveType }
        if (homePageClass != null && homeNeed != null) {
            runCatching {
                environment.registrar.exact(HOOK_LIVE_HOME_AUTO, homePageClass, homeNeed.name) {
                    before {
                        result = false
                        markApplied()
                    }
                }
                hooks++
            }.onFailure { failure ->
                environment.logError("feed_auto_refresh_live_home_failed", "[BIL] 直播首页自动刷新拦截注册失败: $failure")
            }
        }

        val areaPageClass = KavaMemberLookup.classOrNull(loader, names.liveAreaPage)
        val areaNeed = areaPageClass?.let { KavaMemberLookup.methodOrNull(it, "needAutoRefresh") }
            ?.takeIf { !it.isStatic && it.returnType == Boolean::class.javaPrimitiveType }
        if (areaPageClass != null && areaNeed != null) {
            runCatching {
                environment.registrar.exact(HOOK_LIVE_AREA_AUTO, areaPageClass, areaNeed.name) {
                    before {
                        result = false
                        markApplied()
                    }
                }
                hooks++
            }.onFailure { failure ->
                environment.logError("feed_auto_refresh_live_area_failed", "[BIL] 直播分区自动刷新拦截注册失败: $failure")
            }
        }

        val liveFragmentClass = KavaMemberLookup.classOrNull(loader, names.liveHomeFragment)
        val flagClass = KavaMemberLookup.classOrNull(loader, names.mixinFlag)
        val tempParamsClass = KavaMemberLookup.classOrNull(loader, names.liveTemporaryParams)
        val liveShowMethod = if (liveFragmentClass != null && flagClass != null) {
            KavaMemberLookup.methodOrNull(liveFragmentClass, "onFragmentShow", flagClass)
                ?.takeIf { !it.isStatic && it.returnType == Void.TYPE }
        } else {
            null
        }
        val exitRefreshGetter = tempParamsClass?.let { KavaMemberLookup.methodOrNull(it, "getExitHomeRefresh") }
            ?.takeIf { it.isStatic && it.returnType == Int::class.javaPrimitiveType }

        if (liveFragmentClass != null && flagClass != null && liveShowMethod != null &&
            tempParamsClass != null && exitRefreshGetter != null
        ) {
            val liveShowDepth = ThreadLocal<Int?>()
            runCatching {
                environment.registrar.exact(HOOK_LIVE_SHOW_SCOPE, liveFragmentClass, liveShowMethod.name, flagClass) {
                    before {
                        liveShowDepth.set((liveShowDepth.get() ?: 0) + 1)
                    }
                    after {
                        val next = (liveShowDepth.get() ?: 0) - 1
                        if (next <= 0) liveShowDepth.remove() else liveShowDepth.set(next)
                    }
                }
                environment.registrar.exact(HOOK_LIVE_EXIT_REFRESH, tempParamsClass, exitRefreshGetter.name) {
                    before {
                        val depth = liveShowDepth.get() ?: return@before
                        if (!FeedAutoRefreshGuardPolicy.shouldSuppressLiveShowRefresh(depth)) return@before
                        result = FeedAutoRefreshGuardPolicy.LIVE_EXIT_HOME_SKIP_REFRESH
                        markApplied()
                    }
                }
                hooks += 2
            }.onFailure { failure ->
                environment.logError("feed_auto_refresh_live_show_failed", "[BIL] 直播首页切回刷新拦截注册失败: $failure")
            }
        }

        return hooks
    }

    private fun installDynamicShowRefresh(
        loader: ClassLoader,
        environment: HookEnvironment,
        markApplied: () -> Unit
    ): Int {
        val dynamicClass = KavaMemberLookup.classOrNull(loader, names.dynamicHomeTabFragment) ?: return 0
        val flagClass = KavaMemberLookup.classOrNull(loader, names.mixinFlag) ?: return 0
        val showMethod = KavaMemberLookup.methodOrNull(dynamicClass, "onFragmentShow", flagClass)
            ?.takeIf { !it.isStatic && it.returnType == Void.TYPE }
            ?: return 0
        val refreshMethod = KavaMemberLookup.methodOrNull(dynamicClass, "onRefresh")
            ?.takeIf { !it.isStatic && it.returnType == Void.TYPE }
            ?: return 0
        val getViewMethod = KavaMemberLookup.inheritedMethodOrNull(dynamicClass, "getView")
            ?.takeIf { !it.isStatic && View::class.java.isAssignableFrom(it.returnType) }
            ?: return 0
        val recyclerAccess = RecyclerItemCountAccess.resolve(loader, names) ?: return 0

        val activeShowFragments = ThreadLocal<ArrayDeque<Any>?>()
        return runCatching {
            environment.registrar.exact(HOOK_DYNAMIC_SHOW_SCOPE, dynamicClass, showMethod.name, flagClass) {
                before {
                    val fragment = instance ?: return@before
                    val stack = activeShowFragments.get() ?: ArrayDeque<Any>(2).also(activeShowFragments::set)
                    stack.addLast(fragment)
                }
                after {
                    val stack = activeShowFragments.get() ?: return@after
                    val fragment = instance
                    if (stack.isNotEmpty() && (fragment == null || stack.peekLast() === fragment)) {
                        stack.removeLast()
                    } else if (fragment != null) {
                        val iter = stack.descendingIterator()
                        while (iter.hasNext()) {
                            if (iter.next() === fragment) {
                                iter.remove()
                                break
                            }
                        }
                    }
                    if (stack.isEmpty()) activeShowFragments.remove()
                }
            }
            environment.registrar.exact(HOOK_DYNAMIC_REFRESH, dynamicClass, refreshMethod.name) {
                before {
                    val stack = activeShowFragments.get() ?: return@before
                    val fragment = instance ?: return@before
                    if (stack.isEmpty() || stack.peekLast() !== fragment) return@before
                    val hasLoaded = hasLoadedRecyclerItems(fragment, getViewMethod, recyclerAccess)
                    if (!FeedAutoRefreshGuardPolicy.shouldSuppressDynamicShowRefresh(
                            inFragmentShow = true,
                            hasLoadedItems = hasLoaded
                        )
                    ) {
                        return@before
                    }
                    result = null
                    markApplied()
                }
            }
            2
        }.onFailure { failure ->
            environment.logError("feed_auto_refresh_dynamic_failed", "[BIL] 动态首页自动刷新拦截注册失败: $failure")
        }.getOrDefault(0)
    }

    private fun hasLoadedRecyclerItems(
        fragment: Any,
        getViewMethod: Method,
        recyclerAccess: RecyclerItemCountAccess
    ): Boolean {
        val root = runCatching { getViewMethod.invoke(fragment) as? View }.getOrNull() ?: return false
        val views = ArrayList<View>(16)
        val depths = IntArray(MAX_VIEW_SCAN_NODES + 16)
        views.add(root)
        depths[0] = 0
        var visited = 0
        while (views.isNotEmpty() && visited < MAX_VIEW_SCAN_NODES) {
            val last = views.size - 1
            val view = views.removeAt(last)
            val depth = depths[last]
            visited++
            if (recyclerAccess.hasItems(view)) return true
            if (depth >= MAX_VIEW_SCAN_DEPTH || view !is ViewGroup) continue
            for (index in view.childCount - 1 downTo 0) {
                if (views.size >= depths.size) break
                val child = view.getChildAt(index) ?: continue
                depths[views.size] = depth + 1
                views.add(child)
            }
        }
        return false
    }

    private fun findUniqueInstanceVoidMethod(
        owner: Class<*>,
        vararg parameterTypes: Class<*>
    ): Method? {
        val matches = KavaMemberLookup.declaredMethods(owner) { method ->
            !method.isStatic &&
                !method.isSynthetic &&
                !method.isBridge &&
                method.returnType == Void.TYPE &&
                method.parameterTypes.contentEquals(parameterTypes)
        }
        return matches.singleOrNull()
    }

    private class RecyclerItemCountAccess(
        private val recyclerClass: Class<*>,
        private val getAdapter: Method,
        private val getItemCount: Method,
        private val getLayoutManager: Method?,
        private val canScrollVertically: Method?
    ) {
        fun hasItems(view: View): Boolean {
            if (!recyclerClass.isInstance(view)) return false
            // 动态页顶部横向 UP 头像条也是更浅层的 RecyclerView；若存在 LayoutManager 且不可纵向滚动，
            // 说明不是主动态流，跳过以避免主动态流冷启尚未加载时被误拦首刷。
            val lmGetter = getLayoutManager
            if (lmGetter != null) {
                val layoutManager = runCatching { lmGetter.invoke(view) }.getOrNull()
                val verticalCheck = canScrollVertically
                if (layoutManager != null && verticalCheck != null) {
                    val vertical = runCatching { verticalCheck.invoke(layoutManager) as? Boolean }.getOrNull()
                    if (vertical == false) return false
                }
            }
            val adapter = runCatching { getAdapter.invoke(view) }.getOrNull() ?: return false
            val count = runCatching { getItemCount.invoke(adapter) as? Int }.getOrNull() ?: return false
            return count > 0
        }

        companion object {
            fun resolve(loader: ClassLoader, names: HostNames): RecyclerItemCountAccess? {
                val rv = KavaMemberLookup.classOrNull(loader, names.recyclerView) ?: return null
                val getAdapter = KavaMemberLookup.inheritedMethodOrNull(rv, "getAdapter")
                    ?.takeIf { !it.isStatic }
                    ?: return null
                val adapterClass = getAdapter.returnType
                val getItemCount = KavaMemberLookup.inheritedMethodOrNull(adapterClass, "getItemCount")
                    ?.takeIf { !it.isStatic && it.returnType == Int::class.javaPrimitiveType }
                    ?: return null
                val getLayoutManager = KavaMemberLookup.inheritedMethodOrNull(rv, "getLayoutManager")
                    ?.takeIf { !it.isStatic }
                val canScrollVertically = getLayoutManager?.returnType?.let { lmClass ->
                    KavaMemberLookup.inheritedMethodOrNull(lmClass, "canScrollVertically")
                        ?.takeIf { !it.isStatic && it.returnType == Boolean::class.javaPrimitiveType }
                }
                return RecyclerItemCountAccess(rv, getAdapter, getItemCount, getLayoutManager, canScrollVertically)
            }
        }
    }

    /** 宿主类名；单测可注入同形状替身类，生产始终使用默认值。 */
    internal data class HostNames(
        val autoRefreshComponent: String = "com.bilibili.pegasus.components.AutoRefreshComponent",
        val pegasusFlush: String = "com.bilibili.pegasus.data.request.PegasusFlush",
        val pegasusDdConfig: String = "com.bilibili.pegasus.PegasusDDConfigKt",
        val windowPaneStyleComponent: String = "com.bilibili.pegasus.components.windowpane.WindowPaneStyleComponent",
        val windowSizeClass: String = "androidx.window.core.layout.WindowSizeClass",
        val hotPageConfig: String = "com.bilibili.pegasus.api.modelv2.HotPageConfig",
        val liveHomeFeedPage: String = "com.bilibili.bililive.extension.api.home.BiliLiveHomeFeedPage",
        val liveAreaPage: String = "com.bilibili.bililive.extension.api.home.BiliLiveAreaPage",
        val liveHomeFragment: String = "com.bilibili.bililive.biz.livehome.indexfeed.ui.live.home.LiveHomeFragment",
        val liveTemporaryParams: String = "com.bilibili.bililive.shared.router.LiveTemporaryParams",
        val dynamicHomeTabFragment: String = "com.bilibili.bplus.followinglist.home.DynamicHomeTabFragment",
        val mixinFlag: String = "com.bilibili.lib.ui.mixin.Flag",
        val recyclerView: String = "androidx.recyclerview.widget.RecyclerView"
    )

    companion object {
        const val ID = "feed_auto_refresh_guard"
        const val CHANNEL_STATUS = "feed_auto_refresh_guard_status"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val MAX_VIEW_SCAN_NODES = 64
        private const val MAX_VIEW_SCAN_DEPTH = 12

        internal const val HOOK_PEGASUS_AUTO = "feed_guard.pegasus.auto_refresh"
        internal const val HOOK_PEGASUS_FOLD_KEEP = "feed_guard.pegasus.fold_keep"
        internal const val HOOK_PEGASUS_WIDE_KEEP = "feed_guard.pegasus.wide_keep"
        internal const val HOOK_PEGASUS_WINDOW_PANE = "feed_guard.pegasus.window_pane"
        internal const val HOOK_HOT_AUTO = "feed_guard.hot.auto_refresh"
        internal const val HOOK_LIVE_HOME_AUTO = "feed_guard.live.home_auto_refresh"
        internal const val HOOK_LIVE_AREA_AUTO = "feed_guard.live.area_auto_refresh"
        internal const val HOOK_LIVE_SHOW_SCOPE = "feed_guard.live.show_scope"
        internal const val HOOK_LIVE_EXIT_REFRESH = "feed_guard.live.exit_refresh"
        internal const val HOOK_DYNAMIC_SHOW_SCOPE = "feed_guard.dynamic.show_scope"
        internal const val HOOK_DYNAMIC_REFRESH = "feed_guard.dynamic.refresh"
    }
}

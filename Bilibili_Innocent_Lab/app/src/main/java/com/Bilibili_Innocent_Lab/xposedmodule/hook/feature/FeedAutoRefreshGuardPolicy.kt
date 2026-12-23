// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

/**
 * 阻止非手动刷新推荐流（首页推荐 / 热门 / 直播首页 / 动态首页）的纯策略边界。
 *
 * 只拦截后台返回、切页超时、窗口/平板布局变化、气泡召回等非手动刷新；
 * 始终放行下拉刷新、点击/双击标签手动刷新、空列表冷启动首刷、上拉加载更多与账号切换。
 */
internal object FeedAutoRefreshGuardPolicy {

    private val KNOWN_AUTO_PEGASUS_FLUSH_NAMES = setOf(
        "AUTO_BACK_FROM_BACKGROUND",
        "AUTO_BACK_FROM_OTHER_PAGE",
        "AUTO_BACK_FROM_BEHAVIOR"
    )

    private val EXPLICIT_MANUAL_OR_REQUIRED_PEGASUS_FLUSH_NAMES = setOf(
        "NORMAL",
        "PULL_DOWN",
        "PULL_UP",
        "TAB_CLICK",
        "TAB_CLICK_WITH_OFFSET",
        "TAB_DOUBLE_CLICK",
        "TOP_REFRESH_BUTTON_CLICK",
        "BOTTOM_REFRESH_BUTTON_CLICK",
        "LOGIN_CHANGE",
        "SWITCH_STYLE",
        "VIDEO_MODE_CHANGE",
        "FLUSH_ON_BACK_PRESS",
        "INTEREST",
        "REFRESH_GUIDANCE",
        "HOME_TAB_REFRESH_GUIDANCE",
        "FLUSH_TAB_SWITCH_COLUMN",
        "SWITCH_PEGASUS_RECOMMEND_MODE",
        "SWITCH_RECOMMEND_MODE_FROM_GUIDANCE",
        "SWITCH_RECOMMEND_MODE_FROM_SETTINGS"
    )

    /** LiveHomeFragment.onFragmentShow 中表示“跳过自动刷新”的宿主常量值。 */
    const val LIVE_EXIT_HOME_SKIP_REFRESH = 1

    /**
     * 仅拦截明确属于自动刷新的 [com.bilibili.pegasus.data.request.PegasusFlush] 枚举项。
     * 未知的 `AUTO_*` 未来变体按前缀兜底，手动/必要枚举名永不拦截。
     */
    fun isAutoRefreshFlushName(enumName: String?): Boolean {
        val name = enumName?.trim().orEmpty()
        if (name.isEmpty()) return false
        if (name in EXPLICIT_MANUAL_OR_REQUIRED_PEGASUS_FLUSH_NAMES) return false
        return name in KNOWN_AUTO_PEGASUS_FLUSH_NAMES || name.startsWith("AUTO_")
    }

    /**
     * `WindowPaneStyleComponent` 在窗口尺寸或折叠状态变化时以 `refreshOnChange = true`
     * 触发重排与整页重刷；改为 `false` 可保留全部列数/边距/适配器重排并跳过刷新。
     */
    fun shouldSuppressWindowPaneRefresh(refreshOnChangeArg: Boolean): Boolean = refreshOnChangeArg

    /**
     * `DynamicHomeTabFragment.onFragmentShow` 在切回动态标签（`FLAG_HIDDEN`）或气泡召回时
     * 会同步调用 `onRefresh()`。仅当该调用发生在 `onFragmentShow` 内且列表已加载过内容时抑制，
     * 从而保留冷启动空列表首刷、下拉刷新和底部标签主动刷新。
     */
    fun shouldSuppressDynamicShowRefresh(
        inFragmentShow: Boolean,
        hasLoadedItems: Boolean
    ): Boolean = inFragmentShow && hasLoadedItems

    /**
     * 仅在 `LiveHomeFragment.onFragmentShow` 执行栈内短路 `LiveTemporaryParams.getExitHomeRefresh()`，
     * 避免改变宿主其他页面的全局临时状态。
     */
    fun shouldSuppressLiveShowRefresh(inLiveShowDepth: Int): Boolean = inLiveShowDepth > 0

    internal data class CoverageSummary(
        val applicableUnits: Int,
        val installedUnits: Int,
        val hookCount: Int
    ) {
        val hasCoverage: Boolean get() = installedUnits > 0 && hookCount > 0
        val complete: Boolean get() = applicableUnits > 0 && installedUnits == applicableUnits
    }
}

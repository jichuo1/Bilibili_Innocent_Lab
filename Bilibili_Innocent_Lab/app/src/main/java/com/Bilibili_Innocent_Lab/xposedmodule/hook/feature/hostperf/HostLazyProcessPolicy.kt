// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import java.util.Locale

/**
 * 宿主 `:web` 与 `:widgetProvider` 懒启动判定策略（纯函数，无 Android 依赖）。
 *
 * 仅保留低风险、可证伪的冷启预热与空小组件广播节流判定：
 * - 严禁拦截 `MallPreloadService` 的 `action == null` 显式调用，避免误伤真实业务跳转；
 * - 严禁硬编码宿主小组件提供者名单，改为消费异步刷新的 `WidgetInventorySnapshot`；
 * - 任何缓存缺失、未就绪、非权威、过期或时钟异常场景一律 fail-open 放行。
 */
internal object HostLazyProcessPolicy {
    const val TARGET_PACKAGE = "tv.danmaku.bili"

    const val SMALL_APP_SERVICE = "com.bilibili.lib.fasthybrid.SmallAppService"
    const val MALL_PRELOAD_SERVICE = "com.bilibili.opd.app.bizcommon.hybridruntime.preload.MallPreloadService"
    const val NEUL_SERVICE = "com.bilibili.opd.app.bizcommon.hybridruntime.neul.NeulService"

    const val ACTION_PRELOAD_BY_URL = "action_preload_by_url"
    const val ACTION_PRELOAD_BY_URLS = "action_preload_by_urls"

    const val WIDGET_ACTION_PREFIX = "tv.danmaku.bili.action.appwidget."
    const val SYSTEM_WIDGET_ACTION_PREFIX = "android.appwidget.action."

    const val WIDGET_CACHE_TTL_MS = 30_000L
    const val WIDGET_REFRESH_MIN_INTERVAL_MS = 2_000L

    private val PREWARM_WEB_SERVICES: Set<String> = setOf(
        SMALL_APP_SERVICE,
        MALL_PRELOAD_SERVICE,
        NEUL_SERVICE
    )

    private val WIDGET_BYPASS_EXACT_ACTIONS: Set<String> = setOf(
        "tv.danmaku.bili.action.appwidget.AUTO_ADD_WIDGET",
        "tv.danmaku.bili.action.appwidget.ADD_WIDGET",
        "tv.danmaku.bili.action.appwidget.PIN_WIDGET",
        "tv.danmaku.bili.action.appwidget.PREPARE_WIDGET",
        "tv.danmaku.bili.action.appwidget.WIDGET_CLICK_GUIDE",
        "com.bilibili.biligame.WIDGET_ADDED"
    )

    private val WIDGET_BYPASS_TOKENS: List<String> = listOf(
        "ADD_WIDGET",
        "PIN_WIDGET",
        "PREPARE_WIDGET",
        "WIDGET_ADDED",
        "WIDGET_ADD",
        "WIDGET_PIN",
        "WIDGET_GUIDE",
        "REQUEST_PIN",
        "PREPARE_PIN"
    )

    internal data class WidgetInventorySnapshot(
        val knownProviderClasses: Set<String>,
        val activeProviderClasses: Set<String>,
        val refreshedAtMs: Long,
        val authoritative: Boolean
    )

    internal enum class WidgetBroadcastDecision {
        ALLOW,
        ALLOW_AND_REFRESH,
        ALLOW_AND_INVALIDATE_REFRESH,
        SKIP
    }

    /**
     * 判断该 Intent 组件是否属于受管 `:web` 预热服务（用于独立上报 `OBSERVED` 证据）。
     */
    fun isPrewarmWebServiceCandidate(
        componentPackageName: String?,
        componentClassName: String?
    ): Boolean {
        if (componentPackageName != null && componentPackageName != TARGET_PACKAGE) return false
        return componentClassName != null && componentClassName in PREWARM_WEB_SERVICES
    }

    /**
     * 判断本次 `startService` / `bindService` 是否属于纯预热 `:web` 的空转服务。
     *
     * - `SmallAppService`：Android 8+ 仅用于提前唤醒 `:web` 进程的空壳服务。
     * - `NeulService`：后台预建 `NeulPool` 会员购 WebView 池，`onBind` 返回 `null`。
     * - `MallPreloadService`：**仅**拦截显式 `action_preload_by_url(s)` 预加载动作；
     *   `action == null` 或其他业务动作一律放行，避免误伤带 extras 的显式拉起。
     */
    fun shouldSkipPrewarmWebService(
        componentPackageName: String?,
        componentClassName: String?,
        action: String?
    ): Boolean {
        if (componentPackageName != null && componentPackageName != TARGET_PACKAGE) return false
        return when (componentClassName) {
            SMALL_APP_SERVICE, NEUL_SERVICE -> true
            MALL_PRELOAD_SERVICE -> action == ACTION_PRELOAD_BY_URL || action == ACTION_PRELOAD_BY_URLS
            else -> false
        }
    }

    /**
     * `KDownloader` 懒绑定目标选择：
     * - 1 参重载直接返回 `primary`；
     * - 2 参重载仅在明确读到 `enableKmp != null` 时按开关选择，读失败/为 `null` 一律返回 `null`（fail-open）。
     */
    fun chooseKDownloader(
        isTwoParam: Boolean,
        primary: Any?,
        fallback: Any?,
        enableKmp: Boolean?
    ): Any? {
        if (primary == null) return null
        if (!isTwoParam) return primary
        if (enableKmp == null) return null
        return if (enableKmp || fallback == null) primary else fallback
    }

    /**
     * 判断广播动作是否属于系统桌面小组件生命周期或显式添加/固定/引导动作。
     * 命中时始终放行并立即使异步缓存失效、触发后台重刷。
     */
    fun isWidgetBypassAction(action: String?): Boolean {
        if (action.isNullOrEmpty()) return false
        if (action.startsWith(SYSTEM_WIDGET_ACTION_PREFIX)) return true
        if (action in WIDGET_BYPASS_EXACT_ACTIONS) return true
        val upper = action.uppercase(Locale.ROOT)
        return WIDGET_BYPASS_TOKENS.any { token -> upper.contains(token) }
    }

    /**
     * 依据异步刷新的 `WidgetInventorySnapshot` 零 IPC 判定 `:widgetProvider` 广播是否跳过。
     *
     * 所有未就绪、非权威、时钟不可用（`nowMs <= 0L`）、倒退或过期场景一律 fail-open 放行。
     */
    fun decideWidgetBroadcast(
        targetPackage: String?,
        componentClassName: String?,
        action: String?,
        snapshot: WidgetInventorySnapshot?,
        nowMs: Long,
        ttlMs: Long = WIDGET_CACHE_TTL_MS
    ): WidgetBroadcastDecision {
        if (targetPackage != null && targetPackage != TARGET_PACKAGE) {
            return WidgetBroadcastDecision.ALLOW
        }
        if (isWidgetBypassAction(action)) {
            return WidgetBroadcastDecision.ALLOW_AND_INVALIDATE_REFRESH
        }
        val isPrefixMatch = !action.isNullOrEmpty() && action.startsWith(WIDGET_ACTION_PREFIX)
        val hasComponent = !componentClassName.isNullOrEmpty()
        val isKnownProvider = hasComponent && snapshot != null && componentClassName in snapshot.knownProviderClasses
        if (!isPrefixMatch && !isKnownProvider) {
            return WidgetBroadcastDecision.ALLOW
        }
        if (snapshot == null || !snapshot.authoritative) {
            return WidgetBroadcastDecision.ALLOW_AND_REFRESH
        }
        if (nowMs <= 0L || snapshot.refreshedAtMs <= 0L || nowMs < snapshot.refreshedAtMs ||
            nowMs - snapshot.refreshedAtMs >= ttlMs
        ) {
            return WidgetBroadcastDecision.ALLOW_AND_REFRESH
        }
        if (hasComponent) {
            if (componentClassName !in snapshot.knownProviderClasses) {
                return WidgetBroadcastDecision.ALLOW
            }
            return if (componentClassName in snapshot.activeProviderClasses) {
                WidgetBroadcastDecision.ALLOW
            } else {
                WidgetBroadcastDecision.SKIP
            }
        }
        return if (snapshot.knownProviderClasses.isNotEmpty() && snapshot.activeProviderClasses.isEmpty()) {
            WidgetBroadcastDecision.SKIP
        } else {
            WidgetBroadcastDecision.ALLOW
        }
    }

    /**
     * 仅在宿主从后台返回前台（可见 Activity 0 -> >0）时立即失效小组件缓存并触发异步刷新，
     * 避免用户在桌面刚添加小组件切回 B 站后广播被旧快照拦截。
     */
    fun shouldInvalidateWidgetCacheOnForeground(
        previousStartedCount: Int,
        newStartedCount: Int
    ): Boolean = previousStartedCount <= 0 && newStartedCount > 0
}

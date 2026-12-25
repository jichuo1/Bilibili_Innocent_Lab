// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

/**
 * 宿主子进程（`:web` / `:download`）懒启动判定策略。
 *
 * 仅拦截冷启动静置期的纯预热/空转唤醒路径，绝不拦截真实用户触发的 WebView / 小程序 /
 * 会员购 / 离线缓存 / 通用下载 / 游戏下载请求。
 */
internal object HostLazyProcessPolicy {
    const val SMALL_APP_SERVICE = "com.bilibili.lib.fasthybrid.SmallAppService"
    const val MALL_PRELOAD_SERVICE = "com.bilibili.opd.app.bizcommon.hybridruntime.preload.MallPreloadService"
    const val NEUL_SERVICE = "com.bilibili.opd.app.bizcommon.hybridruntime.neul.NeulService"
    const val VIDEO_DOWNLOAD_SERVICE_V2 = "video.biz.offline.base.facade.service.VideoDownloadServiceV2"
    const val AD_DOWNLOAD_SERVICE = "com.bilibili.ad.core.apkdownload.ADDownloadService"
    const val STORAGE_PROVIDER_AUTHORITY = "tv.danmaku.bili.provider.StorageProvider"

    private const val ACTION_PRELOAD_BY_URL = "action_preload_by_url"
    private const val ACTION_PRELOAD_BY_URLS = "action_preload_by_urls"
    private const val WIDGET_ACTION_PREFIX = "tv.danmaku.bili.action.appwidget."

    private val WIDGET_ADD_ACTIONS = setOf(
        "tv.danmaku.bili.action.appwidget.AUTO_ADD_WIDGET",
        "com.bilibili.biligame.WIDGET_ADDED"
    )

    val WIDGET_PROVIDER_COMPONENTS: List<String> = listOf(
        "tv.danmaku.bili.appwidget.upcard.UpCardAppWidget",
        "tv.danmaku.bili.appwidget.hotlist.HotListAppWidget",
        "tv.danmaku.bili.appwidget.hotword.HotWordAppWidget",
        "tv.danmaku.bili.appwidget.followdrama.DramaFollowAppWidget",
        "com.bilibili.digital.widget.smallwidget.DigitalSmallAppWidget",
        "com.bilibili.digital.widget.mediumwidget.DigitalMediumAppWidget",
        "com.bilibili.biligame.ui.widget.component.GameSmallInfoWidget",
        "com.bilibili.biligame.ui.widget.component.GameLargeInfoWidget"
    )

    private val WIDGET_PROVIDER_COMPONENT_SET: Set<String> = WIDGET_PROVIDER_COMPONENTS.toSet()

    /**
     * 判断本次 `startService` / `bindService` 是否属于冷启动纯预热 `:web` 的空转服务。
     *
     * - `SmallAppService`：Android 8+ 上 `onCreate` 为显式空操作、`onBind` 返回空 `Binder()`、
     *   `onStartCommand` 返回 `0`，唯一作用是 `"awakeWebProcess"` 提前拉起 `:web` 进程。
     * - `MallPreloadService`：仅在首页空闲时借 `action_preload_by_url(s)` 预渲染会员购 WebView。
     * - `NeulService`：仅在 `:web` 后台预创建/维护 `NeulPool` 会员购 WebView 池（`onBind` 返回
     *   `null`，未预热时所有打开操作均直接回退常规按需打开，无功能损失）。
     */
    fun shouldSkipPrewarmWebService(componentClassName: String?, action: String?): Boolean = when (componentClassName) {
        SMALL_APP_SERVICE, NEUL_SERVICE -> true
        MALL_PRELOAD_SERVICE -> action == null || action == ACTION_PRELOAD_BY_URL || action == ACTION_PRELOAD_BY_URLS
        else -> false
    }

    /**
     * 判断本次 `startService` / `bindService` 是否在 `VideoDownloadClientV2$init$1` 同步阶段
     * 试图冷启动拉起 `VideoDownloadServiceV2`。
     */
    fun shouldSkipColdStartVideoDownloadService(
        componentClassName: String?,
        inColdStartInit: Boolean
    ): Boolean = inColdStartInit && componentClassName == VIDEO_DOWNLOAD_SERVICE_V2

    /**
     * 判断本次 `startService` / `bindService` 是否在信息流广告卡曝光被动调用
     * `GAdDownload.init(Context, WhiteApk, IExtraInfo)` 的作用域内试图拉起 `ADDownloadService`。
     *
     * 本地已安装校验与内存缓存照常执行，仅阻止被动曝光拉起 `:download`（及其连锁的 WebView 沙箱）；
     * 用户真实点击广告下载走 `handleDownload` 时作用域外照常按需启动。
     */
    fun shouldSkipPassiveAdDownloadService(
        componentClassName: String?,
        inPassiveAdInit: Boolean
    ): Boolean = inPassiveAdInit && componentClassName == AD_DOWNLOAD_SERVICE

    /**
     * 判断 `VideoDownloadClientV2$init$1.invokeSuspend` 当前是否处于 `DataStorageWrapper.n()`
     * 刚完成、即将执行冷启动 `startService`/`bindService`/`autoResumeOrPause` 的恢复点（`label == 1`）。
     *
     * 若 `DataStorageWrapper.n()` 异常失败（`kotlin.Result$Failure`），交还宿主原逻辑抛出或处理。
     */
    fun shouldShortCircuitVideoDownloadInitResume(label: Int, resumeOutcomeClassName: String?): Boolean {
        if (label != 1) return false
        return resumeOutcomeClassName != "kotlin.Result\$Failure"
    }

    /**
     * 判断本次 `ContentResolver` 访问是否指向仅读取本机存储路径与 `storage` SharedPreferences 的
     * `StorageProvider`（在清单中声明于 `:download`，冷启动后约 9 秒查询 `"primary"` 即可拉起整个
     * 450MB/149 线程的 `:download` 进程；改在主进程同实例化就地执行返回完全一致的 `MatrixCursor`）。
     */
    fun shouldServeStorageProviderLocally(authority: String?): Boolean =
        authority == STORAGE_PROVIDER_AUTHORITY

    /**
     * 解析一次宿主自发广播对应的 `:widgetProvider` 桌面小组件提供者列表。
     *
     * 命中时调用方需先通过 `AppWidgetManager.getAppWidgetIds` 实时核对桌面是否存在对应小组件实例：
     * - 存在任意实例 → 完整放行广播，不影响桌面小组件刷新；
     * - 桌面 0 实例 → 跳过该自发广播，避免点击底栏等常规交互无故拉起 ~200 MB PSS 的 `:widgetProvider`。
     *
     * 显式引导添加小组件的动作（`AUTO_ADD_WIDGET` / `WIDGET_ADDED`）始终放行。
     */
    fun resolveTargetWidgetProviders(componentClassName: String?, action: String?): List<String> {
        if (action != null && action in WIDGET_ADD_ACTIONS) return emptyList()
        if (!componentClassName.isNullOrEmpty()) {
            return if (componentClassName in WIDGET_PROVIDER_COMPONENT_SET) {
                listOf(componentClassName)
            } else {
                emptyList()
            }
        }
        if (action != null && action.startsWith(WIDGET_ACTION_PREFIX)) {
            return WIDGET_PROVIDER_COMPONENTS
        }
        return emptyList()
    }

    private const val FALLBACK_CHROME_VERSION = "131.0.0.0"

    /**
     * 构造与系统 Android WebView 等价的默认 User-Agent，避免冷启动仅为了读取一行 UA 字符串（如
     * `AdInfoUtil.getUA`）就触发 `WebSettings.getDefaultUserAgent` 启动 Chromium 浏览器内核、
     * 16 条后台线程与独立渲染沙箱进程 `SandboxedProcessService0:0`。
     */
    fun buildLightweightWebViewUserAgent(
        androidRelease: String?,
        deviceModel: String?,
        buildId: String?,
        webViewVersionName: String?
    ): String {
        val release = androidRelease?.trim().takeUnless { it.isNullOrEmpty() } ?: "10"
        val model = deviceModel?.trim().takeUnless { it.isNullOrEmpty() } ?: "K"
        val buildSuffix = buildId?.trim().takeUnless { it.isNullOrEmpty() }?.let { " Build/$it" }.orEmpty()
        val chromeVersion = sanitizeChromeVersion(webViewVersionName)
        return "Mozilla/5.0 (Linux; Android $release; $model$buildSuffix; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/$chromeVersion Mobile Safari/537.36"
    }

    internal fun sanitizeChromeVersion(rawVersion: String?): String {
        val trimmed = rawVersion?.trim().orEmpty()
        if (trimmed.isEmpty()) return FALLBACK_CHROME_VERSION
        val token = trimmed.substringBefore(' ').substringBefore('-')
        val valid = token.isNotEmpty() &&
            token.any { it == '.' } &&
            token.all { it in '0'..'9' || it == '.' } &&
            !token.startsWith('.') &&
            !token.endsWith('.')
        return if (valid) token else FALLBACK_CHROME_VERSION
    }
}

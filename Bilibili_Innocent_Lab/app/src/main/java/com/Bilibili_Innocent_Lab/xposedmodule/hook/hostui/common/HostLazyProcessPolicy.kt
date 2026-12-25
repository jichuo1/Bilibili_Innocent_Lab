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
    const val STORAGE_PROVIDER_AUTHORITY = "tv.danmaku.bili.provider.StorageProvider"

    private const val ACTION_PRELOAD_BY_URL = "action_preload_by_url"
    private const val ACTION_PRELOAD_BY_URLS = "action_preload_by_urls"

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
}

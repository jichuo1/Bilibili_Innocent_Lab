// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostLazyProcessPolicyTest {

    @Test
    fun `blocks SmallAppService NeulService and MallPreloadService prewarm actions only`() {
        assertTrue(HostLazyProcessPolicy.shouldSkipPrewarmWebService(HostLazyProcessPolicy.SMALL_APP_SERVICE, null))
        assertTrue(HostLazyProcessPolicy.shouldSkipPrewarmWebService(HostLazyProcessPolicy.SMALL_APP_SERVICE, "any"))
        assertTrue(HostLazyProcessPolicy.shouldSkipPrewarmWebService(HostLazyProcessPolicy.NEUL_SERVICE, null))
        assertTrue(HostLazyProcessPolicy.shouldSkipPrewarmWebService(HostLazyProcessPolicy.NEUL_SERVICE, "any"))
        assertTrue(
            HostLazyProcessPolicy.shouldSkipPrewarmWebService(
                HostLazyProcessPolicy.MALL_PRELOAD_SERVICE,
                "action_preload_by_url"
            )
        )
        assertTrue(
            HostLazyProcessPolicy.shouldSkipPrewarmWebService(
                HostLazyProcessPolicy.MALL_PRELOAD_SERVICE,
                "action_preload_by_urls"
            )
        )
        assertTrue(
            HostLazyProcessPolicy.shouldSkipPrewarmWebService(
                HostLazyProcessPolicy.MALL_PRELOAD_SERVICE,
                null
            )
        )
        assertFalse(
            HostLazyProcessPolicy.shouldSkipPrewarmWebService(
                HostLazyProcessPolicy.MALL_PRELOAD_SERVICE,
                "action_open_real_page"
            )
        )
        assertFalse(
            HostLazyProcessPolicy.shouldSkipPrewarmWebService(
                "tv.danmaku.ijk.media.player.services.IjkMediaPlayerLocalService",
                null
            )
        )
        assertFalse(
            HostLazyProcessPolicy.shouldSkipPrewarmWebService(
                HostLazyProcessPolicy.VIDEO_DOWNLOAD_SERVICE_V2,
                null
            )
        )
    }

    @Test
    fun `defers VideoDownloadServiceV2 only while inside cold-start init`() {
        assertTrue(
            HostLazyProcessPolicy.shouldSkipColdStartVideoDownloadService(
                HostLazyProcessPolicy.VIDEO_DOWNLOAD_SERVICE_V2,
                inColdStartInit = true
            )
        )
        assertFalse(
            HostLazyProcessPolicy.shouldSkipColdStartVideoDownloadService(
                HostLazyProcessPolicy.VIDEO_DOWNLOAD_SERVICE_V2,
                inColdStartInit = false
            )
        )
        assertFalse(
            HostLazyProcessPolicy.shouldSkipColdStartVideoDownloadService(
                "kntr.base.downloader.KDownloadService",
                inColdStartInit = true
            )
        )

        assertTrue(
            HostLazyProcessPolicy.shouldSkipPassiveAdDownloadService(
                "com.bilibili.ad.core.apkdownload.ADDownloadService",
                inPassiveAdInit = true
            )
        )
        assertFalse(
            HostLazyProcessPolicy.shouldSkipPassiveAdDownloadService(
                "com.bilibili.ad.core.apkdownload.ADDownloadService",
                inPassiveAdInit = false
            )
        )
        assertFalse(
            HostLazyProcessPolicy.shouldSkipPassiveAdDownloadService(
                "kntr.base.downloader.KDownloadService",
                inPassiveAdInit = true
            )
        )
    }

    @Test
    fun `short-circuits VideoDownloadClientV2 init only at post-storage resume without failure`() {
        assertFalse(HostLazyProcessPolicy.shouldShortCircuitVideoDownloadInitResume(label = 0, resumeOutcomeClassName = "kotlin.Unit"))
        assertTrue(HostLazyProcessPolicy.shouldShortCircuitVideoDownloadInitResume(label = 1, resumeOutcomeClassName = "kotlin.Unit"))
        assertTrue(HostLazyProcessPolicy.shouldShortCircuitVideoDownloadInitResume(label = 1, resumeOutcomeClassName = null))
        assertFalse(
            HostLazyProcessPolicy.shouldShortCircuitVideoDownloadInitResume(
                label = 1,
                resumeOutcomeClassName = "kotlin.Result\$Failure"
            )
        )
        assertFalse(HostLazyProcessPolicy.shouldShortCircuitVideoDownloadInitResume(label = 2, resumeOutcomeClassName = "kotlin.Unit"))
    }

    @Test
    fun `localizes only Bilibili StorageProvider authority`() {
        assertTrue(HostLazyProcessPolicy.shouldServeStorageProviderLocally(HostLazyProcessPolicy.STORAGE_PROVIDER_AUTHORITY))
        assertFalse(HostLazyProcessPolicy.shouldServeStorageProviderLocally("tv.danmaku.bili.providers.VideoDownloadProvider"))
        assertFalse(HostLazyProcessPolicy.shouldServeStorageProviderLocally("settings"))
        assertFalse(HostLazyProcessPolicy.shouldServeStorageProviderLocally(null))
    }

    @Test
    fun `builds standards-compliant lightweight WebView user agent without loading Chromium`() {
        val ua = HostLazyProcessPolicy.buildLightweightWebViewUserAgent(
            androidRelease = "16",
            deviceModel = "Mi 10",
            buildId = "BP2A.250605.031.A3",
            webViewVersionName = "159.0.8154.107"
        )
        org.junit.Assert.assertEquals(
            "Mozilla/5.0 (Linux; Android 16; Mi 10 Build/BP2A.250605.031.A3; wv) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/159.0.8154.107 Mobile Safari/537.36",
            ua
        )

        val fallback = HostLazyProcessPolicy.buildLightweightWebViewUserAgent(
            androidRelease = " ",
            deviceModel = null,
            buildId = "",
            webViewVersionName = "invalid-version"
        )
        org.junit.Assert.assertEquals(
            "Mozilla/5.0 (Linux; Android 10; K; wv) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36",
            fallback
        )
    }

    @Test
    fun `resolves widget provider broadcast targets while preserving widget add actions`() {
        org.junit.Assert.assertEquals(
            listOf("tv.danmaku.bili.appwidget.upcard.UpCardAppWidget"),
            HostLazyProcessPolicy.resolveTargetWidgetProviders(
                "tv.danmaku.bili.appwidget.upcard.UpCardAppWidget",
                "tv.danmaku.bili.action.appwidget.MANUAL_CLICK"
            )
        )
        assertTrue(
            HostLazyProcessPolicy.resolveTargetWidgetProviders(
                "tv.danmaku.bili.appwidget.upcard.UpCardAppWidget",
                "tv.danmaku.bili.action.appwidget.AUTO_ADD_WIDGET"
            ).isEmpty()
        )
        assertTrue(
            HostLazyProcessPolicy.resolveTargetWidgetProviders(
                "com.bilibili.biligame.ui.widget.component.GameSmallInfoWidget",
                "com.bilibili.biligame.WIDGET_ADDED"
            ).isEmpty()
        )
        org.junit.Assert.assertEquals(
            HostLazyProcessPolicy.WIDGET_PROVIDER_COMPONENTS,
            HostLazyProcessPolicy.resolveTargetWidgetProviders(
                null,
                "tv.danmaku.bili.action.appwidget.LOGIN_CHANGE"
            )
        )
        assertTrue(
            HostLazyProcessPolicy.resolveTargetWidgetProviders(
                "com.bilibili.lib.push.MiMessageReceiver",
                "com.xiaomi.mipush.RECEIVE_MESSAGE"
            ).isEmpty()
        )
        assertTrue(
            HostLazyProcessPolicy.resolveTargetWidgetProviders(
                null,
                "android.intent.action.BATTERY_CHANGED"
            ).isEmpty()
        )
    }
}

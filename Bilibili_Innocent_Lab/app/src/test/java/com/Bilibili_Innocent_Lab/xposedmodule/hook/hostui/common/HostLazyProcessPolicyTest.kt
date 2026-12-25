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
}

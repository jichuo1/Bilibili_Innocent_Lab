// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SponsorDetailHandoffTest {

    private fun video(index: Int): SponsorVideoId {
        val bvid = requireNotNull(SponsorVideoId.bvidFromAvid(10_000L + index))
        return SponsorVideoId(bvid, 20_000L + index)
    }

    @Test
    fun matchesActiveAndPausedDetailVideoAndRefreshesWhileInStory() {
        var now = 1_000L
        val handoff = SponsorDetailHandoff(
            clock = { now },
            handoffWindowMs = 10_000L,
            continuityWindowMs = 30_000L,
            closedGraceWindowMs = 3_000L
        )
        val first = video(1)
        val other = video(2)

        assertFalse(handoff.matchesDetailHandoff(first))

        // Session.start() 立即写入，即使 Story onResume 早于 Detail onPause 也能匹配。
        handoff.recordDetailActive(first)
        assertTrue(handoff.matchesDetailHandoff(first))
        assertFalse(handoff.matchesDetailHandoff(other))

        // Detail onPause 刷新交接时间窗。
        now += 8_000L
        handoff.recordDetailPaused(first)
        now += 8_000L
        assertTrue(handoff.matchesDetailHandoff(first))

        // Story 活跃期间续期交接窗口；非交接视频调用 refreshHandoffWindow 绝不能伪造交接。
        handoff.refreshHandoffWindow(first)
        handoff.refreshHandoffWindow(other)
        assertFalse(handoff.matchesDetailHandoff(other))
        now += 9_000L
        assertTrue(handoff.matchesDetailHandoff(first))

        // 超过交接时间窗后自动失效。
        now += 1_001L
        assertFalse(handoff.matchesDetailHandoff(first))
    }

    @Test
    fun switchingDetailVideoImmediatelyInvalidatesPreviousHandoff() {
        var now = 5_000L
        val handoff = SponsorDetailHandoff(clock = { now })
        val first = video(1)
        val second = video(2)

        handoff.recordDetailActive(first)
        assertTrue(handoff.matchesDetailHandoff(first))

        now += 500L
        handoff.recordDetailActive(second)
        assertFalse(handoff.matchesDetailHandoff(first))
        assertTrue(handoff.matchesDetailHandoff(second))

        // 旧详情页滞后回调 onPause 不得覆盖已切换的新详情视频。
        now += 200L
        handoff.recordDetailPaused(first)
        assertFalse(handoff.matchesDetailHandoff(first))
        assertTrue(handoff.matchesDetailHandoff(second))
    }

    @Test
    fun clearDetailSessionKeepsInFlightGraceWindowThenExpiresBothHandoffAndBlocked() {
        var now = 10_000L
        val handoff = SponsorDetailHandoff(
            clock = { now },
            handoffWindowMs = 120_000L,
            continuityWindowMs = 300_000L,
            closedGraceWindowMs = 5_000L
        )
        val v = video(1)

        handoff.recordDetailActive(v)
        handoff.recordBlockedReason(v, "seg-1", "confirmed")
        handoff.clearDetailSession(v)

        // 刚关闭处于宽限期内：正在切入竖屏全屏的在途交接不被提前误清。
        now += 2_000L
        assertTrue(handoff.matchesDetailHandoff(v))
        assertEquals(mapOf("seg-1" to "confirmed"), handoff.readBlockedReasons(v))

        // 无 Story 续期且超过宽限期后，交接与跨页封锁记忆均自动失效，隔久重看恢复自动跳过。
        now += 3_001L
        assertFalse(handoff.matchesDetailHandoff(v))
        assertTrue(handoff.readBlockedReasons(v).isEmpty())
    }

    @Test
    fun storyRefreshDuringClosedGraceWindowReclaimsActiveHandoff() {
        var now = 10_000L
        val handoff = SponsorDetailHandoff(
            clock = { now },
            handoffWindowMs = 60_000L,
            continuityWindowMs = 120_000L,
            closedGraceWindowMs = 5_000L
        )
        val v = video(1)

        handoff.recordDetailActive(v)
        handoff.recordBlockedReason(v, "seg-undo", "undo")
        handoff.clearDetailSession(v)

        now += 2_000L
        handoff.refreshHandoffWindow(v)

        // 超过宽限期仍在正常交接窗口内有效。
        now += 10_000L
        assertTrue(handoff.matchesDetailHandoff(v))
        assertEquals(mapOf("seg-undo" to "undo"), handoff.readBlockedReasons(v))
    }

    @Test
    fun clockRegressionFailsClosedForHandoffAndContinuity() {
        var now = 50_000L
        val handoff = SponsorDetailHandoff(clock = { now })
        val v = video(1)

        handoff.recordDetailActive(v)
        handoff.recordBlockedReason(v, "seg-1", "confirmed")
        assertTrue(handoff.matchesDetailHandoff(v))

        now = 49_999L
        assertFalse(handoff.matchesDetailHandoff(v))
        assertTrue(handoff.readBlockedReasons(v).isEmpty())
    }

    @Test
    fun lruEvictsLeastRecentlyUsedVideoAndRejectsInvalidCodes() {
        var now = 1_000L
        val handoff = SponsorDetailHandoff(clock = { now }, maxEntries = 16)
        val videos = (1..17).map(::video)

        for (index in 0 until 16) {
            now += 10L
            handoff.recordBlockedReason(videos[index], "seg-$index", "confirmed")
        }
        // 访问第 0 个视频刷新 LRU 热度，使第 1 个视频成为最久未使用项。
        now += 10L
        assertEquals(mapOf("seg-0" to "confirmed"), handoff.readBlockedReasons(videos[0]))

        now += 10L
        handoff.recordBlockedReason(videos[16], "seg-16", "undo")

        assertEquals(mapOf("seg-0" to "confirmed"), handoff.readBlockedReasons(videos[0]))
        assertTrue(handoff.readBlockedReasons(videos[1]).isEmpty())
        assertEquals(mapOf("seg-16" to "undo"), handoff.readBlockedReasons(videos[16]))

        // 非法 UUID 或未登记原因短码一律 fail-closed 忽略，且返回快照不可反向污染内部状态。
        val target = videos[16]
        handoff.recordBlockedReason(target, "bad uuid with space", "confirmed")
        handoff.recordBlockedReason(target, "seg-unknown", "raw-exception-text")
        assertEquals(mapOf("seg-16" to "undo"), handoff.readBlockedReasons(target))
    }

    @Test
    fun playbackPolicyAndControllerSyncCrossPageBlockedReasonsWithoutBlockingPreAdSeek() {
        var now = 1_000L
        val handoff = SponsorDetailHandoff(clock = { now })
        val v = video(1)
        val seg = SponsorSegment("seg-ad-1", 20_000L, 40_000L, 120_000L)

        // 场景 A：详情页未跳过前手动拖到广告前（inRange=false），不应写入封锁；切竖屏后应正常自动跳过。
        val preSeekPolicy = SponsorPlaybackPolicy(
            automatic = true,
            initialBlocked = handoff.readBlockedReasons(v),
            onSegmentBlocked = { uuid, reason -> handoff.recordBlockedReason(v, uuid, reason) }
        )
        preSeekPolicy.load(listOf(seg))
        preSeekPolicy.progress(10_000L, 120_000L, now)
        preSeekPolicy.externalSeekStart(now)
        now += 100L
        preSeekPolicy.externalSeekComplete(12_000L)
        assertTrue(handoff.readBlockedReasons(v).isEmpty())

        // 切入竖屏全屏，播放到广告段内应正常触发自动跳过并回写 confirmed。
        val storyPolicy = SponsorPlaybackPolicy(
            automatic = true,
            tailGuardMs = 1_500L,
            initialBlocked = handoff.readBlockedReasons(v),
            onSegmentBlocked = { uuid, reason -> handoff.recordBlockedReason(v, uuid, reason) }
        )
        storyPolicy.load(listOf(seg))
        storyPolicy.progress(22_000L, 120_000L, now)
        val autoReq = storyPolicy.request(playing = true, nowMs = now)
        assertNotNull(autoReq)
        now += 200L
        assertTrue(storyPolicy.confirm(40_000L, now))
        assertEquals(mapOf("seg-ad-1" to "confirmed"), handoff.readBlockedReasons(v))

        // 退回详情页重建控制器：读取到 confirmed，不再重复自动跳过且初始注入不重复触发回调。
        var echoed = 0
        val resumedDetailController = createController(
            video = v,
            segment = seg,
            posMs = 25_000L,
            nowProvider = { now },
            initialBlocked = handoff.readBlockedReasons(v),
            onSegmentBlocked = { _, _ -> echoed++ }
        )
        resumedDetailController.start()
        assertEquals(0, echoed)
        assertEquals(0, resumedDetailController.seeks.size)
        assertTrue(resumedDetailController.diagnostics.contains("auto.denied.blocked.confirmed"))

        // 撤销后切页同样不得重复自动跳过。
        val undoVideo = video(9)
        val detailPolicy = SponsorPlaybackPolicy(
            automatic = true,
            onSegmentBlocked = { uuid, reason -> handoff.recordBlockedReason(undoVideo, uuid, reason) }
        )
        detailPolicy.load(listOf(seg))
        detailPolicy.progress(22_000L, 120_000L, now)
        assertNotNull(detailPolicy.request(playing = true, nowMs = now))
        now += 100L
        assertTrue(detailPolicy.confirm(40_000L, now))
        now += 500L
        assertNotNull(detailPolicy.requestUndo(now))
        assertFalse(handoff.readBlockedReasons(undoVideo).isEmpty())

        val storyAfterUndo = SponsorPlaybackPolicy(
            automatic = true,
            initialBlocked = handoff.readBlockedReasons(undoVideo)
        )
        storyAfterUndo.load(listOf(seg))
        storyAfterUndo.progress(22_000L, 120_000L, now)
        assertNull(storyAfterUndo.request(playing = true, nowMs = now))
    }

    @Test
    fun controllerSyncsExternalSeekInsideRangeAndMarkerAndFailureReasons() {
        var now = 2_000L
        val handoff = SponsorDetailHandoff(clock = { now })
        val v1 = video(1)
        val v2 = video(2)
        val v3 = video(3)
        val seg = SponsorSegment("seg-1", 20_000L, 40_000L, 120_000L)

        // 1. 拖入商单区间内 -> external-seek 跨页同步
        val p1 = SponsorPlaybackPolicy(
            automatic = true,
            onSegmentBlocked = { uuid, reason -> handoff.recordBlockedReason(v1, uuid, reason) }
        )
        p1.load(listOf(seg))
        p1.progress(10_000L, 120_000L, now)
        p1.externalSeekStart(now)
        p1.externalSeekComplete(25_000L)
        assertEquals(mapOf("seg-1" to "external-seek"), handoff.readBlockedReasons(v1))

        val p1Resumed = SponsorPlaybackPolicy(automatic = true, initialBlocked = handoff.readBlockedReasons(v1))
        p1Resumed.load(listOf(seg))
        p1Resumed.progress(25_000L, 120_000L, now)
        assertNull(p1Resumed.request(playing = true, nowMs = now))
        assertEquals("blocked.external-seek", p1Resumed.autoDenial(playing = true, nowMs = now))

        // 2. 点击进度条起点标记 -> marker-start 跨页同步
        val p2 = SponsorPlaybackPolicy(
            automatic = true,
            onSegmentBlocked = { uuid, reason -> handoff.recordBlockedReason(v2, uuid, reason) }
        )
        p2.load(listOf(seg))
        p2.progress(10_000L, 120_000L, now)
        assertNotNull(p2.requestMarkerJump(20_000L, p2.currentRanges.single(), isStart = true, nowMs = now))
        assertEquals(mapOf("seg-1" to "marker-start"), handoff.readBlockedReasons(v2))

        // 3. 跳转失败 -> failed 跨页同步
        val p3 = SponsorPlaybackPolicy(
            automatic = true,
            onSegmentBlocked = { uuid, reason -> handoff.recordBlockedReason(v3, uuid, reason) }
        )
        p3.load(listOf(seg))
        p3.progress(25_000L, 120_000L, now)
        val req = requireNotNull(p3.request(playing = true, nowMs = now))
        p3.fail(req.serial)
        assertEquals(mapOf("seg-1" to "failed"), handoff.readBlockedReasons(v3))
    }

    @Test
    fun longStoryWatchExceedingHandoffWindowSurvivesPauseAndRebind() {
        var now = 1_000L
        val handoff = SponsorDetailHandoff(
            clock = { now },
            handoffWindowMs = 120_000L,
            continuityWindowMs = 300_000L,
            closedGraceWindowMs = 10_000L
        )
        val v = video(1)
        val unrelated = video(2)

        handoff.recordDetailActive(v)
        handoff.recordDetailPaused(v)
        now += 500L
        handoff.recordStoryHandoffActive(v)
        // 非交接视频调用 recordStoryHandoffActive 绝不伪造交接。
        handoff.recordStoryHandoffActive(unrelated)
        assertFalse(handoff.matchesDetailHandoff(unrelated))

        handoff.recordBlockedReason(v, "seg-1", "confirmed")

        // 竖屏连续观看 6 分钟（远超 120s 交接窗与 300s 延续窗）后息屏/切后台。
        now += 360_000L
        assertTrue(handoff.matchesDetailHandoff(v))
        handoff.recordStoryHandoffPaused(v)

        // 息屏 30 秒后亮屏复绑，仍匹配交接且跨页阻塞记忆保留。
        now += 30_000L
        assertTrue(handoff.matchesDetailHandoff(v))
        assertEquals(mapOf("seg-1" to "confirmed"), handoff.readBlockedReasons(v))

        // 离开活跃所有权超过 120s 后严格按空闲超时回收。
        now += 90_001L
        assertFalse(handoff.matchesDetailHandoff(v))
    }

    @Test
    fun delayedDetailClearWhileStoryHandoffActiveDoesNotExpireAfterGraceWindow() {
        var now = 5_000L
        val handoff = SponsorDetailHandoff(
            clock = { now },
            handoffWindowMs = 120_000L,
            continuityWindowMs = 300_000L,
            closedGraceWindowMs = 10_000L
        )
        val v = video(1)

        handoff.recordDetailActive(v)
        handoff.recordBlockedReason(v, "seg-1", "confirmed")
        handoff.recordDetailPaused(v)
        now += 300L
        handoff.recordStoryHandoffActive(v)

        // 详情页后台播放器释放晚于 Story bind()：不得将正在播放的竖屏会话置为已关闭。
        now += 500L
        handoff.clearDetailSession(v)

        // 超过 10s 宽限期（甚至超过 120s 空闲窗）仍保持有效。
        now += 150_000L
        assertTrue(handoff.matchesDetailHandoff(v))
        assertEquals(mapOf("seg-1" to "confirmed"), handoff.readBlockedReasons(v))

        // 竖屏暂停后才从此刻开始计算空闲窗口。
        handoff.recordStoryHandoffPaused(v)
        now += 5_000L
        assertTrue(handoff.matchesDetailHandoff(v))
        assertEquals(mapOf("seg-1" to "confirmed"), handoff.readBlockedReasons(v))
    }

    @Test
    fun longDetailWatchExceedingContinuityWindowPreservesUndoBlockedIntoStory() {
        var now = 1_000L
        val handoff = SponsorDetailHandoff(
            clock = { now },
            handoffWindowMs = 120_000L,
            continuityWindowMs = 300_000L,
            closedGraceWindowMs = 10_000L
        )
        val v = video(1)

        handoff.recordDetailActive(v)
        now += 30_000L
        handoff.recordBlockedReason(v, "seg-undo", "undo")

        // 详情页前景持续观看 6 分钟（>300s 延续窗与 >120s 交接窗）后切竖屏全屏。
        now += 360_000L
        // 即使透明竖屏页先于 Detail onPause 绑定，也能匹配并保留 undo 记忆。
        assertTrue(handoff.matchesDetailHandoff(v))
        assertEquals(mapOf("seg-undo" to "undo"), handoff.readBlockedReasons(v))

        handoff.recordDetailPaused(v)
        now += 500L
        assertTrue(handoff.matchesDetailHandoff(v))
        assertEquals(mapOf("seg-undo" to "undo"), handoff.readBlockedReasons(v))

        // 切回 Story 接管后再暂停，超过 300s 空闲后仍按上限回收。
        handoff.recordStoryHandoffActive(v)
        handoff.recordStoryHandoffPaused(v)
        now += 300_001L
        assertFalse(handoff.matchesDetailHandoff(v))
        assertTrue(handoff.readBlockedReasons(v).isEmpty())
    }

    @Test
    fun handoffHoldsOnlyValueTypesWithoutAndroidUiOrPlayerReferences() {
        for (field in SponsorDetailHandoff::class.java.declaredFields) {
            val typeName = field.type.name
            assertFalse("SponsorDetailHandoff must not hold Android reference: $typeName", typeName.startsWith("android."))
            assertFalse("SponsorDetailHandoff must not hold theseus reference: $typeName", typeName.contains("theseus"))
        }
    }

    private class ControllerHarness(
        val controller: SponsorPlaybackController,
        val seeks: MutableList<Int>,
        val diagnostics: MutableList<String>
    ) {
        fun start() = controller.start()
    }

    private fun createController(
        video: SponsorVideoId,
        segment: SponsorSegment,
        posMs: Long,
        nowProvider: () -> Long,
        initialBlocked: Map<String, String>,
        onSegmentBlocked: (String, String) -> Unit
    ): ControllerHarness {
        val seeks = mutableListOf<Int>()
        val diagnostics = mutableListOf<String>()
        val port = object : SponsorPlayerPort {
            override fun valid(video: SponsorVideoId): Boolean = true
            override fun position(): Long = posMs
            override fun duration(): Long = 120_000L
            override fun playing(): Boolean = true
            override fun seek(targetMs: Int, valid: () -> Boolean, executing: () -> Unit): Boolean {
                if (!valid()) return false
                executing()
                seeks += targetMs
                return true
            }
        }
        val controller = SponsorPlaybackController(
            video = video,
            automatic = true,
            player = port,
            lookup = { _, deliver ->
                deliver(SponsorFetchResult.Available(listOf(segment)))
                SponsorSegmentRepository.Ticket {}
            },
            main = { it() },
            after = { _, _ -> SponsorSegmentRepository.Ticket {} },
            now = nowProvider,
            hint = {},
            applied = {},
            diagnostic = { event, _ -> diagnostics += event },
            initialBlocked = initialBlocked,
            onSegmentBlocked = onSegmentBlocked
        )
        return ControllerHarness(controller, seeks, diagnostics)
    }
}

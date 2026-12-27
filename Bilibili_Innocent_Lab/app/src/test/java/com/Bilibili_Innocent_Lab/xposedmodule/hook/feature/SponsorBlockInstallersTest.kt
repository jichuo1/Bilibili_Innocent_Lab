// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.app.Activity
import android.app.Instrumentation
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.PluginBackedSponsorSegmentSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.SponsorDetailHandoff
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.SponsorFetchResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.SponsorSegment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.SponsorSegmentRepository
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.SponsorVideoId
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.StoryDetailSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.StoryLookupBudget
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.StoryPlayableIdentity
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.StorySponsorHost
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.StorySponsorSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import org.junit.Assert.*
import org.junit.Test

class SponsorBlockInstallersTest {
    private open class LifecycleBase {
        open fun onResume() {}
    }

    private class LifecycleDetail : LifecycleBase() {
        override fun onResume() {}
        fun onResume(state: Boolean) {}
    }

    private fun environment(
        process: String = "tv.danmaku.bili",
        loader: ClassLoader? = null,
        status: MutableList<Pair<String, String>> = mutableListOf()
    ) = HookEnvironment(
        process,
        loader,
        HookPointRegistry(loader),
        TestHookRegistrar,
        { _, _ -> },
        { _, _ -> },
        { key, value -> status += key to value }
    )

    private val storyRepository: () -> SponsorSegmentRepository = { throw AssertionError("repository must stay lazy") }

    @Test
    fun verifySponsorBlockInstallers() {
        val unusable = object : ClassLoader() {
            override fun loadClass(name: String): Class<*> = throw AssertionError("Unexpected lookup: $name")
        }

        // Detail installer: disabled and secondary processes never reach host lookup or create network workers
        assertEquals(
            FeatureInstallResult.Skipped("disabled"),
            SponsorBlockFeatureInstaller(false, true).install(environment(loader = unusable))
        )
        assertEquals(
            FeatureInstallResult.Skipped("non-main-process"),
            SponsorBlockFeatureInstaller(true, true).install(environment("tv.danmaku.bili:push", unusable))
        )

        // Detail installer: missing loader and missing detail boundary keep the host unchanged
        assertEquals(
            FeatureInstallResult.Skipped("missing-class-loader"),
            SponsorBlockFeatureInstaller(true, false).install(environment())
        )
        val withoutDetail = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == SponsorBlockFeatureInstaller.DETAIL) throw ClassNotFoundException(name)
                return super.loadClass(name, resolve)
            }
        }
        assertEquals(
            FeatureInstallResult.Skipped("missing-detail-activity"),
            SponsorBlockFeatureInstaller(true, false).install(environment(loader = withoutDetail))
        )

        // Detail installer: lifecycle lookup targets the actual no-argument override
        val method = KavaMemberLookup.inheritedMethodOrNull(LifecycleDetail::class.java, "onResume")
        assertEquals(LifecycleDetail::class.java, method?.declaringClass)
        assertEquals(0, method?.parameterCount)

        // Detail installer: framework lifecycle dispatchers carry the actual Activity argument
        for (name in listOf("callActivityOnResume", "callActivityOnPause", "callActivityOnDestroy")) {
            val fwMethod = KavaMemberLookup.methodOrNull(Instrumentation::class.java, name, Activity::class.java)
            assertNotNull(fwMethod)
            assertEquals(Void.TYPE, fwMethod?.returnType)
            assertEquals(listOf(Activity::class.java), fwMethod?.parameterTypes?.toList())
        }

        // Story installer: disabled and secondary processes never reach host lookup or create repository
        assertEquals(
            FeatureInstallResult.Skipped("disabled"),
            SponsorBlockStoryFeatureInstaller(false, true, storyRepository).install(environment(loader = unusable))
        )
        assertEquals(
            FeatureInstallResult.Skipped("non-main-process"),
            SponsorBlockStoryFeatureInstaller(true, true, storyRepository).install(environment("tv.danmaku.bili:push", unusable))
        )

        // Story installer: missing loader keeps the host unchanged
        assertEquals(
            FeatureInstallResult.Skipped("missing-class-loader"),
            SponsorBlockStoryFeatureInstaller(true, false, storyRepository).install(environment())
        )

        // Story installer: missing story structure is reported on its own channel without touching detail feature
        val withoutPager = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == "com.bilibili.video.story.player.StoryPagerPlayer") throw ClassNotFoundException(name)
                return super.loadClass(name, resolve)
            }
        }
        val status = mutableListOf<Pair<String, String>>()
        val storyResult = SponsorBlockStoryFeatureInstaller(true, false, storyRepository)
            .install(environment(loader = withoutPager, status = status))
        assertEquals(FeatureInstallResult.Skipped("missing-story-structure"), storyResult)
        assertEquals(FeatureSkipReason.MISSING_HOST_STRUCTURE, (storyResult as FeatureInstallResult.Skipped).reasonCode)
        assertEquals(listOf("sponsorblock_story_status" to "missing-story-structure"), status)
        assertNotEquals("sponsorblock", SponsorBlockStoryFeatureInstaller.ID)

        // Shared repository: shared by reference, not created per installer
        var created = 0
        val shared = lazy { created++; SponsorSegmentRepository(PluginBackedSponsorSegmentSource(null)) }
        val detail = SponsorBlockFeatureInstaller(false, false, repository = { shared.value })
        val story = SponsorBlockStoryFeatureInstaller(false, false) { shared.value }
        detail.install(environment())
        story.install(environment())
        assertEquals(0, created)
        assertSame(shared.value, shared.value)
        assertEquals(1, created)
        shared.value.close()

        // Detail handoff-only mode: missing story structure stays completely silent (never reports sponsorblock_story_status).
        val handoffStatus = mutableListOf<Pair<String, String>>()
        val handoff = SponsorDetailHandoff(clock = { 1000L })
        val handoffResult = SponsorBlockStoryFeatureInstaller(
            enabled = false,
            automatic = true,
            seekBarHighlight = true,
            detailHandoffEnabled = true,
            detailHandoff = handoff,
            repository = storyRepository
        ).install(environment(loader = withoutPager, status = handoffStatus))
        assertEquals(FeatureInstallResult.Skipped("disabled"), handoffResult)
        assertTrue(handoffStatus.isEmpty())

        // Non-main process and missing classLoader in handoff-only mode skip silently as "disabled".
        assertEquals(
            FeatureInstallResult.Skipped("disabled"),
            SponsorBlockStoryFeatureInstaller(
                enabled = false,
                automatic = true,
                seekBarHighlight = true,
                detailHandoffEnabled = true,
                detailHandoff = handoff,
                repository = storyRepository
            ).install(environment("tv.danmaku.bili:push", unusable, handoffStatus))
        )
        assertEquals(
            FeatureInstallResult.Skipped("disabled"),
            SponsorBlockStoryFeatureInstaller(
                enabled = false,
                automatic = true,
                seekBarHighlight = true,
                detailHandoffEnabled = true,
                detailHandoff = handoff,
                repository = storyRepository
            ).install(environment(loader = null, status = handoffStatus))
        )
        assertTrue(handoffStatus.isEmpty())
    }

    @Test
    fun storySessionDetailHandoffOnlyGatesUnmatchedVideosWithoutNetworkOrBudgetAndSyncsBlockedState() {
        var nowMs = 1_000L
        val handoff = SponsorDetailHandoff(clock = { nowMs })
        val detailAid = 170001L
        val detailCid = 279786L
        val detailVideo = SponsorVideoId(requireNotNull(SponsorVideoId.bvidFromAvid(detailAid)), detailCid)
        val otherAid = 170002L
        val otherCid = 279787L

        var currentPlayable: StoryPlayableIdentity? = StoryPlayableIdentity("p-other", otherAid, otherCid, vupload = true, ugc = true)
        var currentLoadedId: String? = "p-cursor-lag"
        var currentDetails: List<StoryDetailSnapshot> = emptyList()
        var currentPosMs = 10_000L
        val seeks = mutableListOf<Int>()
        val events = mutableListOf<Pair<String, String>>()
        val lookups = mutableListOf<SponsorVideoId>()
        var observedCount = 0
        val host = object : StorySponsorHost {
            override fun alive() = true
            override fun resumed() = true
            override fun state() = StorySponsorSession.PLAYING
            override fun position() = currentPosMs
            override fun duration() = 60_000L
            override fun realPosition() = currentPosMs
            override fun realDuration() = 60_000L
            override fun playable() = currentPlayable
            override fun loadedId() = currentLoadedId
            override fun details() = currentDetails
            override fun seek(targetMs: Int) { seeks += targetMs }
        }
        val zeroBudget = StoryLookupBudget(limit = 0, windowMs = 60_000L, now = { nowMs })
        val segmentUuid = "00000000-0000-4000-8000-000000000099"
        val seg = SponsorSegment(segmentUuid, 5_000L, 20_000L, 60_000L)
        val session = StorySponsorSession(
            host = host,
            automatic = true,
            lookup = { video, deliver ->
                lookups += video
                deliver(SponsorFetchResult.Available(listOf(seg)))
                SponsorSegmentRepository.Ticket { }
            },
            budget = zeroBudget,
            main = { it() },
            after = { _, _ -> SponsorSegmentRepository.Ticket { } },
            now = { nowMs },
            hint = {},
            applied = {},
            diagnostic = { event, detail -> events += event to detail },
            detailHandoffOnly = true,
            detailHandoff = handoff,
            onObserved = { observedCount++ }
        )

        // 0. Empty playable.id must not match empty loadedId or lock rejection prematurely.
        currentPlayable = StoryPlayableIdentity("", otherAid, otherCid, vupload = true, ugc = true)
        currentLoadedId = ""
        session.progressTick()
        assertTrue(lookups.isEmpty())
        assertEquals(0, observedCount)
        assertTrue(events.none { it.first == "bind.denied.handoff-only" })

        // 1. Cursor mismatch must not trigger lookup or lock rejection prematurely.
        currentPlayable = StoryPlayableIdentity("p-other", otherAid, otherCid, vupload = true, ugc = true)
        currentLoadedId = "p-cursor-lag"
        session.progressTick()
        assertTrue(lookups.isEmpty())
        assertEquals(0, observedCount)
        assertTrue(events.none { it.first == "bind.denied.handoff-only" })

        // 2. Non-matching Story item is rejected immediately with zero lookup, zero budget usage, and zero OBSERVED.
        currentLoadedId = "p-other"
        session.progressTick()
        assertTrue(lookups.isEmpty())
        assertEquals(0, observedCount)
        assertEquals(1, events.count { it.first == "bind.denied.handoff-only" })

        // 3. Matching detail handoff item (even with goto != "vertical_av", i.e. ugc = false) bypasses budget, reports OBSERVED, and seeks.
        handoff.recordDetailActive(detailVideo, nowMs)
        session.itemChanged()
        currentPlayable = StoryPlayableIdentity("p-detail", detailAid, detailCid, vupload = true, ugc = true)
        currentLoadedId = "p-detail"
        currentDetails = listOf(
            StoryDetailSnapshot(
                aid = detailAid,
                cid = detailCid,
                bvid = detailVideo.bvid,
                ugc = false,
                playable = true,
                ad = false,
                hasAdInfo = false
            )
        )
        session.progressTick()
        assertEquals(listOf(detailVideo), lookups)
        assertEquals(1, observedCount)
        assertEquals(listOf(20_000), seeks)

        // 4. Undo/blocked state persisted in handoff prevents repeat auto-skip on recreated session.
        handoff.recordBlockedReason(detailVideo, segmentUuid, "undo", nowMs)
        session.itemChanged()
        seeks.clear()
        session.progressTick()
        assertEquals(detailVideo, session.bound)
        assertTrue("Rebound session must honor cross-page undo suppression", seeks.isEmpty())
    }
}

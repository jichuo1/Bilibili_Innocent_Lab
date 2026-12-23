// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook

import com.Bilibili_Innocent_Lab.xposedmodule.hook.config.SnapshotHookConfigSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.config.HookConfigSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences as Keys
import org.junit.Assert.*
import org.junit.Test

class StartupAdapterPlanTest {
    fun defaultsOnlyOmitAuditedOptionalFamiliesAndRetainCopyBindings() {
        val excluded = StartupAdapterPlan.excluded(SnapshotHookConfigSource(emptyMap()))
        assertEquals(13, excluded.size)
        assertNull(StartupAdapterPlan.diagnosticFamily("comment.low"))
        assertNull(StartupAdapterPlan.diagnosticFamily("comment.high"))
        assertFalse("VIDEO_RELATE" in excluded)
        assertNull(StartupAdapterPlan.diagnosticFamily("home.banner"))
    }

    fun eachPurificationSwitchAndSharedTopologyDependencyRetainTheirLocators() {
        for (key in listOf(Keys.REMOVE_COMMENT_SEARCH_LINKS, Keys.REMOVE_COMMENT_EMPTY_GUIDE,
            Keys.REMOVE_COMMENT_VOTE_WIDGETS, Keys.REMOVE_COMMENT_FOLLOW_BUTTONS, Keys.REMOVE_COMMENT_QOE,
            Keys.REMOVE_COMMENT_OPERATIONS, Keys.BLOCK_COMMENT_QUICK_REPLY)) {
            val excluded = StartupAdapterPlan.excluded(SnapshotHookConfigSource(mapOf(key to true)))
            assertFalse("Purification consumer lost: $key", "COMMENT_PURIFY" in excluded)
        }
        val topology = StartupAdapterPlan.excluded(SnapshotHookConfigSource(mapOf(Keys.REPLY_TOPOLOGY_ENABLED to true)))
        assertFalse("COMMENT_TOPOLOGY" in topology)
        assertFalse("COMMENT_FILTER" in topology)
        assertTrue("PLAYER_QUALITY" in topology)
    }

    fun qualityNormalizationAndIndependentFilterConsumersRemainConservative() {
        assertFalse("PLAYER_QUALITY" in StartupAdapterPlan.excluded(SnapshotHookConfigSource(mapOf(Keys.PLAYER_DEFAULT_QUALITY_QN to 80))))
        assertTrue("PLAYER_QUALITY" in StartupAdapterPlan.excluded(SnapshotHookConfigSource(mapOf(Keys.PLAYER_DEFAULT_QUALITY_QN to 999))))
        for (key in listOf(Keys.COMMENT_KEYWORD_FILTER_ENABLED, Keys.COMMENT_MIN_LEVEL_FILTER_ENABLED,
            Keys.COMMENT_USER_FILTER_ENABLED, Keys.REMOVE_AT_ONLY_COMMENTS, Keys.COMMENT_SEMANTIC_FILTER_ENABLED,
            Keys.COMMENT_FISH_FILTER_ENABLED, Keys.COMMENT_PROMO_FILTER_ENABLED)) {
            assertFalse("Filter consumer lost: $key", "COMMENT_FILTER" in
                StartupAdapterPlan.excluded(SnapshotHookConfigSource(mapOf(key to true))))
        }
    }

    private val noReads = object : HookConfigSource {
        override fun getBoolean(key: String, defaultValue: Boolean): Boolean = error("Unexpected config read")
        override fun getInt(key: String, defaultValue: Int): Int = error("Unexpected config read")
        override fun getLong(key: String, defaultValue: Long): Long = error("Unexpected config read")
        override fun getString(key: String, defaultValue: String): String = error("Unexpected config read")
    }

    fun knownChildrenSkipOnlyAuditedMainConsumersWithoutReadingTheirConfiguration() {
        for (process in listOf("tv.danmaku.bili:web", "tv.danmaku.bili:download", "tv.danmaku.bili:ijkservice")) {
            val excluded = StartupAdapterPlan.excludedForProcess(noReads, process, true)
            assertEquals(14, excluded.size)
            assertTrue("VIDEO_RELATE" in excluded)
            assertFalse("COMMENT_LOW" in excluded)
            assertFalse("HOME_BANNER" in excluded)
        }
    }

    fun standardFrameworkAndUnknownProcessesKeepCompleteLookupWithoutConfigReads() {
        for (process in listOf("tv.danmaku.bili", "tv.danmaku.bili:web", "tv.danmaku.bili:future"))
            assertTrue(StartupAdapterPlan.excludedForProcess(noReads, process, false).isEmpty())
        assertTrue(StartupAdapterPlan.excludedForProcess(noReads, "tv.danmaku.bili:future", true).isEmpty())
    }

    fun mainProcessRetainsComplexRelateLookupAndEnabledQuality() {
        val excluded = StartupAdapterPlan.excludedForProcess(SnapshotHookConfigSource(mapOf(Keys.PLAYER_DEFAULT_QUALITY_QN to 80)),
            "tv.danmaku.bili", true)
        assertFalse("VIDEO_RELATE" in excluded)
        assertFalse("PLAYER_QUALITY" in excluded)
        assertTrue("COMMENT_PURIFY" in excluded)
    }

    fun subprocessProfileMatrixSeparatesMainIjkAndBackgroundProcesses() {
        val emptyConfig = SnapshotHookConfigSource(emptyMap(), 1L)
        for (proc in listOf(
            "tv.danmaku.bili",
            "tv.danmaku.bili:ijkservice",
            "tv.danmaku.bili:web",
            "tv.danmaku.bili:download",
            "tv.danmaku.bili:pushservice",
            "tv.danmaku.bili:unknown"
        )) {
            assertTrue(
                "excludedForProcess(..., nPatchRuntime=false) contract must stay empty",
                StartupAdapterPlan.excludedForProcess(emptyConfig, proc, false).isEmpty()
            )
        }

        val main = StartupAdapterPlan.processProfile("tv.danmaku.bili")
        assertEquals(StartupAdapterPlan.ProcessRole.MAIN, main.role)
        assertTrue(main.isMainProcess)
        assertTrue(main.runVersionAdapter)
        assertTrue(main.installMainProcessUiAndFeed)
        assertTrue(main.installIncognitoPrivacy)
        assertTrue(main.installPlayerAvAndCodecs)
        assertTrue(main.installComponentLibraryBlock)

        val ijk = StartupAdapterPlan.processProfile("tv.danmaku.bili:ijkservice")
        assertEquals(StartupAdapterPlan.ProcessRole.IJK_SERVICE, ijk.role)
        assertFalse(ijk.isMainProcess)
        assertFalse(ijk.runVersionAdapter)
        assertFalse(ijk.installMainProcessUiAndFeed)
        assertTrue(ijk.installIncognitoPrivacy)
        assertTrue(ijk.installPlayerAvAndCodecs)
        assertTrue(ijk.installComponentLibraryBlock)

        for (proc in listOf(
            "tv.danmaku.bili:web" to StartupAdapterPlan.ProcessRole.WEB,
            "tv.danmaku.bili:download" to StartupAdapterPlan.ProcessRole.DOWNLOAD,
            "tv.danmaku.bili:pushservice" to StartupAdapterPlan.ProcessRole.BACKGROUND_SERVICE,
            "tv.danmaku.bili:channel" to StartupAdapterPlan.ProcessRole.BACKGROUND_SERVICE,
            "tv.danmaku.bili:daemon" to StartupAdapterPlan.ProcessRole.BACKGROUND_SERVICE,
            "tv.danmaku.bili:other" to StartupAdapterPlan.ProcessRole.UNKNOWN_SUBPROCESS
        )) {
            val profile = StartupAdapterPlan.processProfile(proc.first)
            assertEquals(proc.second, profile.role)
            assertFalse(profile.isMainProcess)
            assertFalse(profile.runVersionAdapter)
            assertFalse(profile.installMainProcessUiAndFeed)
            assertTrue(profile.installIncognitoPrivacy)
            assertFalse(profile.installPlayerAvAndCodecs)
            assertTrue(profile.installComponentLibraryBlock)
        }
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (StartupAdapterPlanTest) -> Unit) {
            val s = StartupAdapterPlanTest()
            block(s)
        }
        runIsolated { s -> s.defaultsOnlyOmitAuditedOptionalFamiliesAndRetainCopyBindings() }
        runIsolated { s -> s.eachPurificationSwitchAndSharedTopologyDependencyRetainTheirLocators() }
        runIsolated { s -> s.qualityNormalizationAndIndependentFilterConsumersRemainConservative() }
        runIsolated { s -> s.knownChildrenSkipOnlyAuditedMainConsumersWithoutReadingTheirConfiguration() }
        runIsolated { s -> s.standardFrameworkAndUnknownProcessesKeepCompleteLookupWithoutConfigReads() }
        runIsolated { s -> s.mainProcessRetainsComplexRelateLookupAndEnabledQuality() }
        runIsolated { s -> s.subprocessProfileMatrixSeparatesMainIjkAndBackgroundProcesses() }
    }
}

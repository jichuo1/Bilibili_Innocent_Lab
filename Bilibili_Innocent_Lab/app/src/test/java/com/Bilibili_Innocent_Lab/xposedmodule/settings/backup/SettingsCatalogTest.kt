// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.settings.backup

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerBufferConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.insight.InsightConfig
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsCatalogTest {
    @Test
    fun `all historical catalog snapshots match introduced versions`() {
        val versions = SettingsCatalogHistoryFixture.versions()
        var verifiedSnapshots = 0
        for (version in versions) {
            if (version >= SettingsCatalog.CATALOG_VERSION) continue
            val expectedIds = SettingsCatalogHistoryFixture.idsAtVersion(version)
            assertEquals(
                "Golden snapshot mismatch for catalog v$version",
                expectedIds,
                SettingsCatalog.specs.filter { it.introducedCatalogVersion <= version }.map { it.id }.sorted()
            )
            verifiedSnapshots++
        }
        assertTrue("Expected at least 69 historical snapshots, verified $verifiedSnapshots", verifiedSnapshots >= 69)
        SettingsCatalog.specs.forEach { spec ->
            assertEquals(spec, SettingsCatalog.byStorageKey[spec.storageKey])
        }
    }

    @Test
    fun `current catalog satisfies global schema security and normalization invariants`() {
        assertEquals(103, SettingsCatalog.CATALOG_VERSION)
        assertEquals(315, SettingsCatalog.specs.size)
        assertEquals(315, SettingsCatalog.specs.map { it.id }.distinct().size)
        assertEquals(315, SettingsCatalog.specs.map { it.storageKey }.distinct().size)
        assertEquals(309, SettingsCatalog.specs.count { it.restorePolicy == RestorePolicy.AUTOMATIC })
        assertEquals(6, SettingsCatalog.specs.count { it.restorePolicy == RestorePolicy.MANUAL })
        assertEquals(198, SettingsCatalog.specs.count { it.type == SettingValueType.BOOLEAN })
        assertEquals(25, SettingsCatalog.specs.count { it.type == SettingValueType.INTEGER })
        assertEquals(92, SettingsCatalog.specs.count { it.type == SettingValueType.STRING })
        assertTrue(SettingsCatalog.specs.all { it.accepts(it.defaultValue) })
        assertTrue(SettingsCatalog.specs.all { it.id.matches(Regex("[a-z0-9][a-z0-9._-]{0,127}")) })

        val roaming = requireNotNull(SettingsCatalog.byId["compat.roaming.enabled"])
        assertEquals(RestorePolicy.MANUAL, roaming.restorePolicy)
        assertTrue(roaming.effects.isEmpty())

        val keys = SettingsCatalog.specs.mapTo(hashSetOf()) { it.storageKey }
        assertFalse(HookEntry.PREF_FREE_COPY_CONFIG_REVISION in keys)
        assertFalse(HookEntry.PREF_PREFS_ALIVE_TS in keys)
        assertFalse("adapt_reset_ts" in keys)
        assertFalse("update_channel" in keys)
        assertFalse("selection_tag" in keys)
        assertFalse(RemoteHookConfigContract.KEY_AI_INSIGHT_API_KEY in keys)
        assertFalse(RemoteHookConfigContract.KEY_VIP_CUSTOM_ACCESS_KEY in keys)
        assertTrue(SettingsCatalog.specs.none { "api_key" in it.id || "api_key" in it.storageKey })

        val quality = requireNotNull(SettingsCatalog.byId["player.default_quality.qn"])
        assertTrue(quality.accepts(SettingValue.IntValue(127)))
        assertFalse(quality.accepts(SettingValue.IntValue(999)))
        assertEquals(SettingValue.IntValue(0), quality.normalizeForBackup(SettingValue.IntValue(999)))

        val level = requireNotNull(SettingsCatalog.byId["comments.minimum_level_filter.level"])
        assertTrue(level.accepts(SettingValue.IntValue(1)))
        assertTrue(level.accepts(SettingValue.IntValue(6)))
        assertFalse(level.accepts(SettingValue.IntValue(0)))
        assertEquals(SettingValue.IntValue(1), level.normalizeForBackup(SettingValue.IntValue(-5)))
        assertEquals(SettingValue.IntValue(6), level.normalizeForBackup(SettingValue.IntValue(99)))

        listOf(
            SettingsCatalog.ID_RECOMMEND_VIDEO_MIN_DURATION,
            SettingsCatalog.ID_RECOMMEND_VIDEO_MAX_DURATION,
            SettingsCatalog.ID_RECOMMEND_VIDEO_MIN_PLAY_COUNT,
            SettingsCatalog.ID_RECOMMEND_VIDEO_MAX_PLAY_COUNT
        ).forEach { id ->
            val metric = requireNotNull(SettingsCatalog.byId[id])
            assertEquals(SettingValue.IntValue(0), metric.defaultValue)
            assertTrue(metric.accepts(SettingValue.IntValue(0)))
            assertTrue(metric.accepts(SettingValue.IntValue(Int.MAX_VALUE)))
            assertFalse(metric.accepts(SettingValue.IntValue(-1)))
        }

        val logLevel = requireNotNull(SettingsCatalog.byId["diagnostics.logging.level"])
        assertTrue(logLevel.accepts(SettingValue.Text(HookEntry.LOG_LEVEL_MINIMAL)))
        assertTrue(logLevel.accepts(SettingValue.Text(HookEntry.LOG_LEVEL_COMPLETE)))
        assertFalse(logLevel.accepts(SettingValue.Text("verbose")))
        assertEquals(SettingValue.Text(HookEntry.LOG_LEVEL_COMPLETE), logLevel.normalizeForBackup(SettingValue.Text("legacy-verbose")))

        val materialColorSpec = requireNotNull(SettingsCatalog.byId[SettingsCatalog.ID_MATERIAL_COLOR_SPEC])
        assertEquals(setOf("2021", "2025"), materialColorSpec.allowedStrings)
        assertFalse(materialColorSpec.accepts(SettingValue.Text("2026")))

        val reasonKeywords = requireNotNull(SettingsCatalog.byId["video.related.reason_filter.keywords"])
        assertEquals(4_096, reasonKeywords.maxStringLength)
        assertTrue(reasonKeywords.accepts(SettingValue.Text("a".repeat(4_096))))
        assertFalse(reasonKeywords.accepts(SettingValue.Text("a".repeat(4_097))))

        val fishSensitivity = requireNotNull(SettingsCatalog.byId[SettingsCatalog.ID_COMMENT_FISH_SENSITIVITY])
        assertEquals(setOf("loose", "standard", "strict"), fishSensitivity.allowedStrings)
        val aiProtocol = requireNotNull(SettingsCatalog.byId["ai_insight.protocol"])
        assertEquals(InsightConfig.IDS, aiProtocol.allowedStrings)
        assertEquals(setOf("jev", "openai", "cloudflare"), SettingsCatalog.byId["compat.semantic_source.3.provider"]?.allowedStrings)

        val bufferMode = requireNotNull(SettingsCatalog.byId["player.buffer.mode"])
        PlayerBufferConfig.supportedModes.forEach { assertTrue(bufferMode.accepts(SettingValue.IntValue(it))) }
        assertFalse(bufferMode.accepts(SettingValue.IntValue(-1)))

        // Preserve incremental contract checks from v84-v86 inside the unified catalog invariant test.
        val added84 = SettingsCatalog.specs.filter { it.introducedCatalogVersion == 84 }.associateBy { it.id }
        assertEquals(setOf("player.frame_interpolation.force_mode", "player.frame_interpolation.mode"), added84.keys)
        val force = added84.getValue("player.frame_interpolation.force_mode")
        assertEquals(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_FORCE_MODE, force.storageKey)
        assertEquals(SettingValue.Bool(false), force.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in force.effects)
        val mode = added84.getValue("player.frame_interpolation.mode")
        assertEquals(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_MODE, mode.storageKey)
        assertEquals(SettingValue.Text(""), mode.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in mode.effects)
        assertTrue(mode.accepts(SettingValue.Text("qcom")) && mode.accepts(SettingValue.Text("rife")))
        assertFalse(mode.accepts(SettingValue.Text("invalid")))
        assertEquals(SettingValue.Text(""), mode.normalizeForBackup(SettingValue.Text("invalid")))

        val added85 = SettingsCatalog.specs.filter { it.introducedCatalogVersion == 85 }.associateBy { it.id }
        assertEquals(setOf("system.env_detection.blocked"), added85.keys)
        assertTrue(ImportEffect.RESTART_BILIBILI in added85.getValue("system.env_detection.blocked").effects)

        val added86 = SettingsCatalog.specs.filter { it.introducedCatalogVersion == 86 }.associateBy { it.id }
        assertEquals(setOf(SettingsCatalog.ID_HOST_PREDICTIVE_BACK), added86.keys)
        assertTrue(ImportEffect.RESTART_BILIBILI in added86.getValue(SettingsCatalog.ID_HOST_PREDICTIVE_BACK).effects)

        val added87 = SettingsCatalog.specs.filter { it.introducedCatalogVersion == 87 }.associateBy { it.id }
        assertEquals(setOf(SettingsCatalog.ID_COMMENT_FISH_ENGINE_MODE), added87.keys)
        val engineMode = added87.getValue(SettingsCatalog.ID_COMMENT_FISH_ENGINE_MODE)
        assertEquals(FeaturePreferences.COMMENT_FISH_ENGINE_MODE, engineMode.storageKey)
        assertEquals(SettingValue.Text(OjinjinEngineMode.DEFAULT.id), engineMode.defaultValue)
        assertEquals(null, engineMode.allowedStrings)
        assertTrue(engineMode.accepts(SettingValue.Text("ojinjinnet_v1_4_0_pro")))
        assertTrue(ImportEffect.RESTART_BILIBILI in engineMode.effects)

        val added95 = SettingsCatalog.specs.filter { it.introducedCatalogVersion == 95 }.associateBy { it.id }
        assertEquals(setOf(SettingsCatalog.ID_VIDEO_RELATE_UGC_ONLY), added95.keys)
        val ugcOnly = added95.getValue(SettingsCatalog.ID_VIDEO_RELATE_UGC_ONLY)
        assertEquals(FeaturePreferences.VIDEO_RELATE_UGC_ONLY, ugcOnly.storageKey)
        assertEquals(SettingValue.Bool(false), ugcOnly.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in ugcOnly.effects)

        val added96 = SettingsCatalog.specs.filter { it.introducedCatalogVersion == 96 }.associateBy { it.id }
        assertEquals(
            setOf(
                SettingsCatalog.ID_FEED_PREVENT_AUTO_REFRESH,
                SettingsCatalog.ID_SPONSORBLOCK_SEEKBAR_HIGHLIGHT
            ),
            added96.keys
        )
        val feedGuard = added96.getValue(SettingsCatalog.ID_FEED_PREVENT_AUTO_REFRESH)
        assertEquals(FeaturePreferences.FEED_PREVENT_AUTO_REFRESH, feedGuard.storageKey)
        assertEquals(SettingValue.Bool(false), feedGuard.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in feedGuard.effects)

        val seekBarHighlight = added96.getValue(SettingsCatalog.ID_SPONSORBLOCK_SEEKBAR_HIGHLIGHT)
        assertEquals(FeaturePreferences.SPONSORBLOCK_SEEKBAR_HIGHLIGHT, seekBarHighlight.storageKey)
        assertEquals(SettingValue.Bool(true), seekBarHighlight.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in seekBarHighlight.effects)

        val added97 = SettingsCatalog.specs.filter { it.introducedCatalogVersion == 97 }.associateBy { it.id }
        assertEquals(
            setOf(
                SettingsCatalog.ID_VIP_AUTO_CLAIM_EXPERIENCE,
                SettingsCatalog.ID_VIP_AUTO_CLAIM_BCOIN
            ),
            added97.keys
        )
        val vipExp = added97.getValue(SettingsCatalog.ID_VIP_AUTO_CLAIM_EXPERIENCE)
        assertEquals(FeaturePreferences.VIP_AUTO_CLAIM_EXPERIENCE, vipExp.storageKey)
        assertEquals(SettingValue.Bool(false), vipExp.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in vipExp.effects)

        val vipBcoin = added97.getValue(SettingsCatalog.ID_VIP_AUTO_CLAIM_BCOIN)
        assertEquals(FeaturePreferences.VIP_AUTO_CLAIM_BCOIN, vipBcoin.storageKey)
        assertEquals(SettingValue.Bool(false), vipBcoin.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in vipBcoin.effects)

        val added98 = SettingsCatalog.specs.filter { it.introducedCatalogVersion == 98 }.associateBy { it.id }
        assertEquals(
            setOf(
                SettingsCatalog.ID_LIVE_PIP_EDGE_HIDE,
                SettingsCatalog.ID_PLAYER_TOOLBAR_ELEMENTS_ENABLED,
                SettingsCatalog.ID_PLAYER_TOOLBAR_ELEMENTS_HIDDEN,
                SettingsCatalog.ID_COMMENT_DISLIKE_AUTO_FOLD_DISABLED,
                SettingsCatalog.ID_COMMENT_REPORT_DEFAULT_UNBLOCK
            ),
            added98.keys
        )
        val livePipEdgeHide = added98.getValue(SettingsCatalog.ID_LIVE_PIP_EDGE_HIDE)
        assertEquals(FeaturePreferences.LIVE_PIP_EDGE_HIDE, livePipEdgeHide.storageKey)
        assertEquals(SettingValue.Bool(false), livePipEdgeHide.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in livePipEdgeHide.effects)

        val toolbarEnabled = added98.getValue(SettingsCatalog.ID_PLAYER_TOOLBAR_ELEMENTS_ENABLED)
        assertEquals(FeaturePreferences.PLAYER_TOOLBAR_ELEMENTS_ENABLED, toolbarEnabled.storageKey)
        assertEquals(SettingValue.Bool(false), toolbarEnabled.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in toolbarEnabled.effects)

        val toolbarHidden = added98.getValue(SettingsCatalog.ID_PLAYER_TOOLBAR_ELEMENTS_HIDDEN)
        assertEquals(FeaturePreferences.PLAYER_TOOLBAR_ELEMENTS_HIDDEN, toolbarHidden.storageKey)
        assertEquals(SettingValue.Text(""), toolbarHidden.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in toolbarHidden.effects)

        val dislikeFold = added98.getValue(SettingsCatalog.ID_COMMENT_DISLIKE_AUTO_FOLD_DISABLED)
        assertEquals(FeaturePreferences.DISABLE_COMMENT_DISLIKE_AUTO_FOLD, dislikeFold.storageKey)
        assertEquals(SettingValue.Bool(false), dislikeFold.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in dislikeFold.effects)

        val reportUnblock = added98.getValue(SettingsCatalog.ID_COMMENT_REPORT_DEFAULT_UNBLOCK)
        assertEquals(FeaturePreferences.DISABLE_COMMENT_REPORT_DEFAULT_BLACKLIST, reportUnblock.storageKey)
        assertEquals(SettingValue.Bool(false), reportUnblock.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in reportUnblock.effects)

        val added99 = SettingsCatalog.specs.filter { it.introducedCatalogVersion == 99 }.associateBy { it.id }
        assertEquals(setOf(SettingsCatalog.ID_COMMENT_PROMO_FILTER), added99.keys)
        val promoFilter = added99.getValue(SettingsCatalog.ID_COMMENT_PROMO_FILTER)
        assertEquals(FeaturePreferences.COMMENT_PROMO_FILTER_ENABLED, promoFilter.storageKey)
        assertEquals(SettingValue.Bool(false), promoFilter.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in promoFilter.effects)

        val added100 = SettingsCatalog.specs.filter { it.introducedCatalogVersion == 100 }.associateBy { it.id }
        assertEquals(
            setOf(
                SettingsCatalog.ID_LIVE_BLOCK_OFFLINE_AUTO_REDIRECT,
                SettingsCatalog.ID_COMMENT_AUTO_EXPAND,
                SettingsCatalog.ID_DETAIL_AUTO_EXPAND
            ),
            added100.keys
        )
        val liveOffline = added100.getValue(SettingsCatalog.ID_LIVE_BLOCK_OFFLINE_AUTO_REDIRECT)
        assertEquals(FeaturePreferences.LIVE_BLOCK_OFFLINE_AUTO_REDIRECT, liveOffline.storageKey)
        assertEquals(SettingValue.Bool(false), liveOffline.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in liveOffline.effects)

        val commentExpand = added100.getValue(SettingsCatalog.ID_COMMENT_AUTO_EXPAND)
        assertEquals(FeaturePreferences.COMMENT_AUTO_EXPAND, commentExpand.storageKey)
        assertEquals(SettingValue.Bool(false), commentExpand.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in commentExpand.effects)

        val detailExpand = added100.getValue(SettingsCatalog.ID_DETAIL_AUTO_EXPAND)
        assertEquals(FeaturePreferences.DETAIL_AUTO_EXPAND, detailExpand.storageKey)
        assertEquals(SettingValue.Bool(false), detailExpand.defaultValue)
        assertTrue(ImportEffect.RESTART_BILIBILI in detailExpand.effects)

        val added101 = SettingsCatalog.specs.filter { it.introducedCatalogVersion == 101 }.associateBy { it.id }
        assertEquals(
            setOf(
                SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION,
                SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION_QUALITY,
                SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION_MODE
            ),
            added101.keys
        )
        val srEnabled = added101.getValue(SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION)
        assertEquals(FeaturePreferences.PLAYER_SUPER_RESOLUTION, srEnabled.storageKey)
        assertEquals(SettingValue.Bool(false), srEnabled.defaultValue)
        assertEquals(RestorePolicy.AUTOMATIC, srEnabled.restorePolicy)
        assertTrue(ImportEffect.RESTART_BILIBILI in srEnabled.effects)
        val srQuality = added101.getValue(SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION_QUALITY)
        assertEquals(FeaturePreferences.PLAYER_SUPER_RESOLUTION_QUALITY, srQuality.storageKey)
        assertEquals(SettingValue.Text("balanced"), srQuality.defaultValue)
        assertTrue(srQuality.accepts(SettingValue.Text("balanced")))
        assertTrue(srQuality.accepts(SettingValue.Text("quality")))
        assertFalse(srQuality.accepts(SettingValue.Text("invalid")))
        assertEquals(SettingValue.Text("balanced"), srQuality.normalizeForBackup(SettingValue.Text("invalid")))
        assertTrue(ImportEffect.RESTART_BILIBILI in srQuality.effects)
        val srMode = added101.getValue(SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION_MODE)
        assertEquals(FeaturePreferences.PLAYER_SUPER_RESOLUTION_MODE, srMode.storageKey)
        assertEquals(SettingValue.Text("auto"), srMode.defaultValue)
        assertTrue(srMode.accepts(SettingValue.Text("auto")))
        assertTrue(srMode.accepts(SettingValue.Text("anime")))
        assertTrue(srMode.accepts(SettingValue.Text("live")))
        assertFalse(srMode.accepts(SettingValue.Text("invalid")))
        assertEquals(SettingValue.Text("auto"), srMode.normalizeForBackup(SettingValue.Text("invalid")))
        assertTrue(ImportEffect.RESTART_BILIBILI in srMode.effects)

        val added102 = SettingsCatalog.specs.filter { it.introducedCatalogVersion == 102 }.associateBy { it.id }
        val expectedHostPerf = mapOf(
            SettingsCatalog.ID_HOST_PERF_IDLE_RENDER to FeaturePreferences.HOST_PERF_IDLE_RENDER,
            SettingsCatalog.ID_HOST_PERF_CHRONOS to FeaturePreferences.HOST_PERF_CHRONOS,
            SettingsCatalog.ID_HOST_PERF_LAZY_PROCESS to FeaturePreferences.HOST_PERF_LAZY_PROCESS,
            SettingsCatalog.ID_HOST_PERF_RUNTIME_TRIM to FeaturePreferences.HOST_PERF_RUNTIME_TRIM
        )
        assertEquals(expectedHostPerf.keys, added102.keys)
        expectedHostPerf.forEach { (id, storageKey) ->
            val spec = added102.getValue(id)
            assertEquals(storageKey, spec.storageKey)
            assertEquals(SettingValue.Bool(false), spec.defaultValue)
            assertEquals(RestorePolicy.AUTOMATIC, spec.restorePolicy)
            assertTrue(ImportEffect.RESTART_BILIBILI in spec.effects)
        }

        val added103 = SettingsCatalog.specs.filter { it.introducedCatalogVersion == 103 }.associateBy { it.id }
        assertEquals(
            setOf(
                SettingsCatalog.ID_PLAYER_AUTO_HDR,
                SettingsCatalog.ID_PLAYER_AUTO_HDR_SCOPE,
                SettingsCatalog.ID_PLAYER_AUTO_HDR_STRENGTH
            ),
            added103.keys
        )
        val hdrEnabled = added103.getValue(SettingsCatalog.ID_PLAYER_AUTO_HDR)
        assertEquals(FeaturePreferences.PLAYER_AUTO_HDR, hdrEnabled.storageKey)
        assertEquals(SettingValue.Bool(false), hdrEnabled.defaultValue)
        assertEquals(RestorePolicy.AUTOMATIC, hdrEnabled.restorePolicy)
        assertTrue(ImportEffect.RESTART_BILIBILI in hdrEnabled.effects)

        val hdrScope = added103.getValue(SettingsCatalog.ID_PLAYER_AUTO_HDR_SCOPE)
        assertEquals(FeaturePreferences.PLAYER_AUTO_HDR_SCOPE, hdrScope.storageKey)
        assertEquals(SettingValue.Text("fullscreen"), hdrScope.defaultValue)
        assertEquals(RestorePolicy.AUTOMATIC, hdrScope.restorePolicy)
        assertTrue(hdrScope.accepts(SettingValue.Text("fullscreen")))
        assertTrue(hdrScope.accepts(SettingValue.Text("all")))
        assertFalse(hdrScope.accepts(SettingValue.Text("ALL")))
        assertFalse(hdrScope.accepts(SettingValue.Text("invalid")))
        assertEquals(SettingValue.Text("fullscreen"), hdrScope.normalizeForBackup(SettingValue.Text("ALL")))
        assertEquals(SettingValue.Text("fullscreen"), hdrScope.normalizeForBackup(SettingValue.Text("invalid")))
        assertTrue(ImportEffect.RESTART_BILIBILI in hdrScope.effects)

        val hdrStrength = added103.getValue(SettingsCatalog.ID_PLAYER_AUTO_HDR_STRENGTH)
        assertEquals(FeaturePreferences.PLAYER_AUTO_HDR_STRENGTH, hdrStrength.storageKey)
        assertEquals(SettingValue.Text("standard"), hdrStrength.defaultValue)
        assertEquals(RestorePolicy.AUTOMATIC, hdrStrength.restorePolicy)
        assertTrue(hdrStrength.accepts(SettingValue.Text("gentle")))
        assertTrue(hdrStrength.accepts(SettingValue.Text("standard")))
        assertTrue(hdrStrength.accepts(SettingValue.Text("vivid")))
        assertFalse(hdrStrength.accepts(SettingValue.Text("VIVID")))
        assertFalse(hdrStrength.accepts(SettingValue.Text("invalid")))
        assertEquals(SettingValue.Text("standard"), hdrStrength.normalizeForBackup(SettingValue.Text("VIVID")))
        assertEquals(SettingValue.Text("standard"), hdrStrength.normalizeForBackup(SettingValue.Text("invalid")))
        assertTrue(ImportEffect.RESTART_BILIBILI in hdrStrength.effects)
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.settings.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliRoamingBackupTest {
    private val planner = SettingsImportPlanner()

    @Test
    fun explicitSwitchesUseBilIdsAndOmissionsPreserveCurrentValues() {
        val plan = planner.plan(
            xml(
                """
                <boolean name="purify_share" value="true" />
                <boolean name="mini_program" value="false" />
                <boolean name="disable_live_room_double_click" value="true" />
                <boolean name="purify_splash" value="true" />
                <string name="custom_accessKey">secret-placeholder</string>
                <boolean name="home.recommend.live.removed" value="true" />
                """
            ),
            snapshot("share.mini_program.direct_link" to SettingValue.Bool(true), "home.recommend.live.removed" to SettingValue.Bool(true))
        )

        assertEquals(ImportSource.BiliRoaming(matchedKeys = 4, skippedKeys = 2), plan.source)
        assertEquals(
            mapOf(
                "share.content.purified" to SettingValue.Bool(true),
                "share.mini_program.direct_link" to SettingValue.Bool(false),
                "live.double_tap.pause" to SettingValue.Bool(true),
                "splash.ads.purified" to SettingValue.Bool(false)
            ),
            plan.writes.associate { it.spec.id to it.value }
        )
        assertEquals(ImportStatus.SOURCE_DEFAULT_SKIPPED, plan.entries.single { it.id == "home.recommend.live.removed" }.status)
        assertFalse(plan.toString().contains("secret-placeholder"))
    }

    @Test
    fun categoriesThresholdsAndSpeedSentinelsShareTheNormalImportPlan() {
        val plan = planner.plan(
            xml(
                """
                <boolean name="hidden" value="true" />
                <boolean name="purify_search" value="true" />
                <boolean name="customize_dynamic_all_rm_up" value="true" />
                <boolean name="customize_dynamic_all_rm_live" value="true" />
                <set name="customize_home_recommend"><string>advertisement</string><string>picture</string></set>
                <set name="purify_story_video_ad_tags" />
                <int name="danmaku_filter_weight" value="8" />
                <long name="target_comment_author_level" value="4" />
                <int name="default_speed" value="100" />
                <int name="long_press_speed" value="300" />
                <boolean name="comment_copy_enhance" value="true" />
                <boolean name="comment_copy" value="true" />
                """
            ),
            snapshot()
        )
        val writes = plan.writes.associate { it.spec.id to it.value }
        assertEquals(ImportSource.BiliRoaming(matchedKeys = 8, skippedKeys = 4), plan.source)
        listOf(
            "search.home_recommend.hidden", "home.top_bar.search_word.hidden", "home.recommend.ads.removed",
            "home.recommend.cm_v2.removed", "home.recommend.pictures.removed", "player.danmaku.weight_filter.enabled",
            "comments.minimum_level_filter.enabled", SettingsCatalog.ID_FREE_COPY_COMMENT, SettingsCatalog.ID_FREE_COPY_DESCRIPTION
        ).forEach { assertEquals(it, SettingValue.Bool(true), writes[it]) }
        assertEquals(SettingValue.Bool(false), writes["home.recommend.vertical.removed"])
        assertEquals(SettingValue.Bool(false), writes["story.ads.removed"])
        assertFalse("dynamic.frequent_visits.hidden" in writes)
        assertFalse("dynamic.up_list.live.removed" in writes)
        assertEquals(SettingValue.IntValue(8), writes[SettingsCatalog.ID_DANMAKU_WEIGHT_MINIMUM])
        assertEquals(SettingValue.IntValue(4), writes["comments.minimum_level_filter.level"])
        assertEquals(SettingValue.IntValue(0), writes[SettingsCatalog.ID_PLAYER_DEFAULT_SPEED])
        assertEquals(SettingValue.IntValue(0), writes[SettingsCatalog.ID_PLAYER_LONG_PRESS_SPEED])
        assertTrue(ImportEffect.REBUILD_FREE_COPY_MIRROR in plan.effects)
    }

    @Test
    fun invalidValuesAndUnsupportedSettingsLeaveBilStateAlone() {
        val plan = planner.plan(
            xml(
                """
                <boolean name="hidden" value="unknown" />
                <boolean name="purify_game" value="true" />
                <int name="danmaku_filter_weight" value="12" />
                <string name="long_press_speed">150</string>
                <boolean name="block_modules" value="true" />
                <boolean name="comment_copy" value="true" />
                """
            ),
            snapshot("player.danmaku.weight_filter.enabled" to SettingValue.Bool(true))
        )

        assertFalse(plan.canApply)
        assertEquals(ImportSource.BiliRoaming(matchedKeys = 0, skippedKeys = 6), plan.source)
    }

    @Test
    fun historicalPlaybackPreferencesKeepOneXAndTranslateMenuMultipliers() {
        val plan = planner.plan(
            xml("""
                <string name="default_playback_speed">1.0</string>
                <string name="playback_speed_override">2.0 1.5 1.25 1 0.75 0.5</string>
                <boolean name="purify_endpage" value="true" />
            """),
            snapshot()
        )
        assertEquals(
            mapOf(
                SettingsCatalog.ID_PLAYER_DEFAULT_SPEED to SettingValue.IntValue(100),
                SettingsCatalog.ID_PLAYER_SPEED_MENU to SettingValue.Text("200,150,125,100,75,50"),
                "player.end_page_recommend.hidden" to SettingValue.Bool(true)
            ),
            plan.writes.associate { it.spec.id to it.value }
        )
    }

    @Test
    fun modernSpeedTakesPrecedenceOverHistoricalValues() {
        val legacy = "<string name=\"default_playback_speed\">1.25</string>"
        val modern = "<int name=\"default_speed\" value=\"100\" />"
        for (body in listOf("$modern\n$legacy", "$legacy\n$modern")) {
            val plan = planner.plan(xml(body), snapshot())
            assertEquals(SettingValue.IntValue(0), plan.writes.single().value)
        }
        val invalid = planner.plan(xml("$legacy\n<string name=\"default_speed\">100</string>"), snapshot())
        assertFalse(invalid.canApply)
    }

    @Test
    fun modernOfficialBackupDoesNotReviveRetiredPlayerSettings() {
        val plan = planner.plan(xml("""
            <boolean name="home_filter_apply_to_relate" value="false" />
            <string name="default_playback_speed">1.25</string>
            <string name="playback_speed_override">2 1.5 1</string>
            <boolean name="purify_endpage" value="true" />
        """), snapshot())
        assertFalse(plan.canApply)
    }

    @Test
    fun classicForkXmlSupportsFloatSpeedsAndItsOwnStoryCategories() {
        val fork = """
            <boolean name="hidden" value="true" />
            <float name="default_playback_speed" value="0.0" />
            <float name="long_press_playback_speed" value="2.25" />
            <set name="filter_story"><string>live</string></set>
        """
        val plan = planner.plan(xml(fork), snapshot("story.courses.removed" to SettingValue.Bool(true)))
        val writes = plan.writes.associate { it.spec.id to it.value }
        assertEquals(SettingValue.IntValue(0), writes[SettingsCatalog.ID_PLAYER_DEFAULT_SPEED])
        assertEquals(SettingValue.IntValue(225), writes[SettingsCatalog.ID_PLAYER_LONG_PRESS_SPEED])
        assertEquals(SettingValue.Bool(false), writes["story.ads.removed"])
        assertEquals(SettingValue.Bool(true), writes["story.live.removed"])
        assertFalse("story.courses.removed" in writes)

        val mixed = planner.plan(xml(fork + "\n<int name=\"default_speed\" value=\"150\" />"), snapshot())
        assertEquals(ImportStatus.CONFLICT, mixed.entries.single { it.id == SettingsCatalog.ID_PLAYER_DEFAULT_SPEED }.status)
    }

    @Test
    fun historicalHomeCategoryOmissionsPreserveNewerBilChoices() {
        val body = """
            <boolean name="hidden" value="true" />
            <set name="customize_home_recommend"><string>advertisement</string></set>
        """
        val current = snapshot(
            "home.recommend.game_promotions.removed" to SettingValue.Bool(true),
            "home.recommend.large.removed" to SettingValue.Bool(true),
            "home.recommend.cm_v2.removed" to SettingValue.Bool(false)
        )
        val historicalWrites = planner.plan(xml(body), current).writes.associate { it.spec.id to it.value }
        assertEquals(SettingValue.Bool(true), historicalWrites["home.recommend.ads.removed"])
        assertFalse("home.recommend.game_promotions.removed" in historicalWrites)
        assertFalse("home.recommend.large.removed" in historicalWrites)
        assertFalse("home.recommend.cm_v2.removed" in historicalWrites)
        val modernWrites = planner.plan(
            xml(body + "\n<int name=\"default_speed\" value=\"100\" />"), current
        ).writes.associate { it.spec.id to it.value }
        assertEquals(SettingValue.Bool(false), modernWrites["home.recommend.game_promotions.removed"])
        assertEquals(SettingValue.Bool(false), modernWrites["home.recommend.large.removed"])
        assertEquals(SettingValue.Bool(true), modernWrites["home.recommend.cm_v2.removed"])
    }

    @Test
    fun homeFiltersUseTheHiddenGateOnlyWhenTheBackupShowsSupport() {
        val body = """
            <boolean name="hidden" value="false" />
            <set name="customize_home_recommend"><string>advertisement</string></set>
        """
        val adsId = "home.recommend.ads.removed"
        val historical = planner.plan(
            xml(body + "\n<string name=\"default_playback_speed\">1.25</string>"), snapshot()
        ).writes.associate { it.spec.id to it.value }
        assertEquals(SettingValue.Bool(true), historical[adsId])
        val modern = planner.plan(
            xml(body + "\n<boolean name=\"home_filter_apply_to_relate\" value=\"false\" />"),
            snapshot(adsId to SettingValue.Bool(true))
        ).writes.associate { it.spec.id to it.value }
        assertEquals(SettingValue.Bool(false), modern[adsId])
        val ambiguous = planner.plan(xml(body), snapshot(adsId to SettingValue.Bool(true)))
        assertFalse(ambiguous.canApply)
    }

    @Test
    fun historicalTitleRulesKeepTheirSwitchAndModernPreferencesWin() {
        val body = """
            <boolean name="hidden" value="true" />
            <boolean name="keywords_filter_title_recommend" value="false" />
            <string name="keywords_filter_title_recommend_list">旧词|第二词</string>
        """
        val enabledId = "home.recommend.title_filter.enabled"
        val rulesId = "home.recommend.title_filter.keywords"
        val historical = planner.plan(xml(body), snapshot()).writes.associate { it.spec.id to it.value }
        assertEquals(mapOf(enabledId to SettingValue.Bool(false), rulesId to SettingValue.Text("旧词\n第二词")), historical)

        val middle = planner.plan(
            xml(body + "\n<int name=\"hide_short_duration_recommend_limit\" value=\"15\" />"), snapshot()
        ).writes.associate { it.spec.id to it.value }
        assertEquals(mapOf(enabledId to SettingValue.Bool(true), rulesId to SettingValue.Text("旧词\n第二词")), middle)

        val modern = planner.plan(
            xml(body + "\n<set name=\"home_filter_keywords_title\"><string>新词</string></set>"), snapshot()
        ).writes.associate { it.spec.id to it.value }
        assertEquals(mapOf(enabledId to SettingValue.Bool(true), rulesId to SettingValue.Text("新词")), modern)

        val stale = planner.plan(xml(body + "\n<boolean name=\"home_filter_prefs_migrated\" value=\"true\" />"), snapshot())
        assertFalse(stale.canApply)
    }

    @Test
    fun titlePatternsAndUnrepresentableDelimitersAreNotConvertedToLiteralRules() {
        val regex = """
            <boolean name="hidden" value="true" />
            <set name="home_filter_keywords_title"><string>^标题.*$</string></set>
            <boolean name="home_filter_title_regex_mode" value="true" />
        """
        assertFalse(planner.plan(xml(regex), snapshot()).canApply)
        val delimiter = """
            <boolean name="hidden" value="true" />
            <set name="home_filter_keywords_title"><string>标题,附注</string></set>
        """
        assertFalse(planner.plan(xml(delimiter), snapshot()).canApply)
    }

    @Test
    fun unaffiliatedXmlDuplicateNamesAndDocumentTypesAreRejected() {
        assertError(BackupFormatError.NO_BILI_ROAMING_SETTINGS, xml("<boolean name=\"unrelated\" value=\"true\" />"))
        assertError(BackupFormatError.INVALID_STRUCTURE, "<settings />".toByteArray())
        assertError(BackupFormatError.INVALID_STRUCTURE, xml("""
            <boolean name="purify_share" value="true" />
            <boolean name="purify_share" value="false" />
        """))
        assertError(BackupFormatError.INVALID_STRUCTURE, """
            <!DOCTYPE map [<!ENTITY local "true">]>
            <map><boolean name="purify_share" value="&local;" /></map>
        """.trimIndent().toByteArray())
    }

    @Test
    fun formatDispatchRetainsNativeIntegrityChecksAndAcceptsXmlWithUtf8Bom() {
        val document = SettingsBackupFactory.createDocument(
            SettingsReader { StoredSetting(false, it.defaultValue) },
            BackupSource("test", 1, "test.app"),
            createdAtEpochMs = 1
        )
        val backup = SettingsBackupCodec.encode(document)
        assertTrue(planner.plan(backup.toByteArray(), snapshot()).source is ImportSource.Bil)
        assertError(BackupFormatError.INVALID_INTEGRITY, backup.replace("test.app", "bad.app").toByteArray())

        val bom = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte())
        val plan = planner.plan(bom + xml("<boolean name=\"purify_share\" value=\"true\" />"), snapshot())
        assertEquals("share.content.purified", plan.writes.single().spec.id)
    }

    private fun assertError(expected: BackupFormatError, bytes: ByteArray) {
        val error = assertThrows(SettingsBackupFormatException::class.java) { planner.plan(bytes, snapshot()) }
        assertEquals(expected, error.error)
    }

    private fun xml(body: String): ByteArray =
        ("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n${body.trimIndent()}\n</map>").toByteArray()

    private fun snapshot(vararg overrides: Pair<String, SettingValue>): SettingsSnapshot {
        val explicit = overrides.toMap()
        return SettingsBackupFactory.snapshot(reader = { spec ->
            explicit[spec.id]?.let { StoredSetting(true, it) } ?: StoredSetting(false, spec.defaultValue)
        })
    }
}

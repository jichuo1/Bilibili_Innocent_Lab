// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.LiveRoomElement
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerLandscapeElement
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerToolbarElement
import com.Bilibili_Innocent_Lab.xposedmodule.settings.ModuleUiSettings
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingValue
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog
import org.junit.Assert.*
import org.junit.Test

class SettingsDependenciesTest {
    fun `mine dimming follows the capsule without discarding a disabled choice`() {
        val key = FeaturePreferences.HOST_MINE_GARB_DIM
        val id = "host.mine.garb_dim.enabled"
        assertTrue(ModuleUiSettings.EMPTY.bool(key))
        assertFalse(SettingsDependencies.available(id, ModuleUiSettings.EMPTY))
        val disabled = ModuleUiSettings.EMPTY.with(key, false)
        val capsule = disabled.with(FeaturePreferences.HOST_BOTTOM_BAR_LIQUID_GLASS, true)
        assertTrue(SettingsDependencies.available(id, capsule))
        assertFalse(capsule.bool(key))
        assertFalse(capsule.with(FeaturePreferences.HOST_BOTTOM_BAR_LIQUID_GLASS, false).bool(key))
    }

    fun `every preference dependency uses real catalog identities and boolean parents`() {
        SettingsDependencies.requirements.forEach { (id, requirement) ->
            if (id != SettingsDependencies.FRAME_MODEL) assertNotNull(id, SettingsCatalog.byId[id])
            requirement.keys.forEach { key ->
                assertTrue(key, SettingsCatalog.byStorageKey[key]?.defaultValue is SettingValue.Bool)
                val parentId = SettingsCatalog.byStorageKey.getValue(key).id
                assertFalse("A child must not disable its own parent", id == parentId)
            }
        }
    }

    fun `frame options lock while off and restore without discarding saved values`() {
        val off = ModuleUiSettings.of { mapOf(
            FeaturePreferences.PLAYER_FRAME_INTERPOLATION to false,
            FeaturePreferences.PLAYER_FRAME_INTERPOLATION_STATUS_TOAST to true,
            FeaturePreferences.PLAYER_FRAME_INTERPOLATION_DISABLE_THERMAL_CONTROL to true,
            FeaturePreferences.PLAYER_FRAME_INTERPOLATION_MAX_FPS to 144
        ) }
        val ids = listOf("player.frame_interpolation.max_fps", "player.frame_interpolation.status_toast",
            "player.frame_interpolation.disable_thermal_control", "player.frame_interpolation.force_mode",
            SettingsDependencies.FRAME_MODEL)
        repeat(3) {
            ids.forEach { assertFalse(it, SettingsDependencies.available(it, off)) }
            val on = off.with(FeaturePreferences.PLAYER_FRAME_INTERPOLATION, true)
            ids.forEach { assertTrue(it, SettingsDependencies.available(it, on)) }
            assertTrue(on.bool(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_STATUS_TOAST))
            assertTrue(on.bool(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_DISABLE_THERMAL_CONTROL))
            assertEquals(144, on.int(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_MAX_FPS))
        }
        assertTrue(off.bool(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_STATUS_TOAST))
        assertEquals(144, off.int(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_MAX_FPS))
        assertTrue(SettingsDependencies.available("player.frame_interpolation.enabled", off))
    }

    fun `forced interpolation backend requires both main switch and force mode while keeping saved choice`() {
        val modeId = "player.frame_interpolation.mode"
        val savedOnlyMode = ModuleUiSettings.EMPTY.with(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_MODE, "rife")
        assertFalse(SettingsDependencies.available(modeId, savedOnlyMode))
        assertFalse(SettingsDependencies.available(modeId, savedOnlyMode.with(FeaturePreferences.PLAYER_FRAME_INTERPOLATION, true)))
        assertFalse(SettingsDependencies.available(modeId, savedOnlyMode.with(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_FORCE_MODE, true)))
        val bothOn = savedOnlyMode
            .with(FeaturePreferences.PLAYER_FRAME_INTERPOLATION, true)
            .with(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_FORCE_MODE, true)
        assertTrue(SettingsDependencies.available(modeId, bothOn))
        assertTrue(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_FORCE_MODE in SettingsDependencies.parentKeys)
        assertEquals("rife", bothOn.with(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_FORCE_MODE, false)
            .string(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_MODE))
    }

    fun `each filter editor follows its own switch instead of neighbouring filters`() {
        val pairs = listOf(
            FeaturePreferences.COMMENT_KEYWORD_FILTER_ENABLED to "comments.keyword_filter.keywords",
            FeaturePreferences.COMMENT_MIN_LEVEL_FILTER_ENABLED to "comments.minimum_level_filter.level",
            FeaturePreferences.COMMENT_USER_FILTER_ENABLED to "comments.user_filter.rules",
            FeaturePreferences.DANMAKU_WEIGHT_FILTER_ENABLED to "player.danmaku.weight_filter.minimum",
            FeaturePreferences.DYNAMIC_KEYWORD_FILTER_ENABLED to "dynamic.keyword_filter.keywords",
            FeaturePreferences.DYNAMIC_AUTHOR_FILTER_ENABLED to "dynamic.author_filter.rules",
            FeaturePreferences.SEARCH_KEYWORD_FILTER_ENABLED to "search.keyword_filter.keywords",
            FeaturePreferences.SEARCH_AUTHOR_FILTER_ENABLED to "search.author_filter.rules",
            FeaturePreferences.HOME_RECOMMEND_TITLE_FILTER_ENABLED to "home.recommend.title_filter.keywords"
        )
        pairs.forEach { (key, id) ->
            val enabled = ModuleUiSettings.EMPTY.with(key, true)
            assertFalse(id, SettingsDependencies.available(id, ModuleUiSettings.EMPTY))
            assertTrue(id, SettingsDependencies.available(id, enabled))
            pairs.filter { it.first != key }.forEach { (_, other) ->
                assertFalse("$id must not unlock $other", SettingsDependencies.available(other, enabled))
            }
        }
    }

    fun `ai comment filter options follow only its own switch and keep saved choices`() {
        val children = listOf(
            "comments.fish_filter.sensitivity", "comments.fish_filter.engine_mode", "comments.fish_filter.built_in_rule",
            "comments.fish_filter.nickname_words", "comments.fish_filter.text_words",
            "comments.fish_filter.whitelist", "comments.fish_filter.protect_high_level",
            "comments.fish_filter.strong_mode"
        )
        val on = ModuleUiSettings.EMPTY.with(FeaturePreferences.COMMENT_FISH_FILTER_ENABLED, true)
        children.forEach { id ->
            assertFalse(id, SettingsDependencies.available(id, ModuleUiSettings.EMPTY))
            assertTrue(id, SettingsDependencies.available(id, on))
            // 相邻的评论过滤开关不能解锁它。
            assertFalse(id, SettingsDependencies.available(id,
                ModuleUiSettings.EMPTY.with(FeaturePreferences.COMMENT_USER_FILTER_ENABLED, true)))
        }
        // 总开关本身没有父级；关闭它不清除保存的取值，保护开关默认仍为开。
        assertTrue(SettingsDependencies.available("comments.fish_filter.enabled", ModuleUiSettings.EMPTY))
        assertTrue(ModuleUiSettings.EMPTY.bool(FeaturePreferences.COMMENT_FISH_PROTECT_HIGH_LEVEL))
        assertTrue(on.with(FeaturePreferences.COMMENT_FISH_FILTER_ENABLED, false)
            .bool(FeaturePreferences.COMMENT_FISH_PROTECT_HIGH_LEVEL))
        assertFalse(ModuleUiSettings.EMPTY.bool(FeaturePreferences.COMMENT_FISH_STRONG_MODE))
        assertTrue(on.with(FeaturePreferences.COMMENT_FISH_STRONG_MODE, true)
            .with(FeaturePreferences.COMMENT_FISH_FILTER_ENABLED, false)
            .bool(FeaturePreferences.COMMENT_FISH_STRONG_MODE))
        val model = on.with(FeaturePreferences.COMMENT_FISH_ENGINE_MODE, "cascade")
        val strong = SettingsCatalog.ID_COMMENT_FISH_STRONG_MODE
        assertFalse(SettingsDependencies.available(strong, model))
        assertTrue(SettingsDependencies.available(strong, model, unavailableFishMode = "cascade"))
        assertFalse(SettingsDependencies.available(strong, model, unavailableFishMode = "custom_local"))
        assertFalse(SettingsDependencies.available(strong, model.with(FeaturePreferences.COMMENT_FISH_FILTER_ENABLED, false),
            unavailableFishMode = "cascade"))
    }

    fun `promo comment filter unlocks shared model sensitivity and whitelist while keeping ai-only rules locked`() {
        val promoOnly = ModuleUiSettings.EMPTY.with(FeaturePreferences.COMMENT_PROMO_FILTER_ENABLED, true)
        val sharedWithPromo = listOf(
            "comments.fish_filter.sensitivity",
            "comments.fish_filter.engine_mode",
            "comments.fish_filter.built_in_rule",
            "comments.fish_filter.whitelist"
        )
        val aiOnly = listOf(
            "comments.fish_filter.nickname_words",
            "comments.fish_filter.text_words",
            "comments.fish_filter.protect_high_level",
            "comments.fish_filter.strong_mode"
        )
        assertTrue(SettingsDependencies.available(SettingsCatalog.ID_COMMENT_PROMO_FILTER, ModuleUiSettings.EMPTY))
        assertTrue(FeaturePreferences.COMMENT_PROMO_FILTER_ENABLED in SettingsDependencies.parentKeys)
        sharedWithPromo.forEach { id ->
            assertFalse(id, SettingsDependencies.available(id, ModuleUiSettings.EMPTY))
            assertTrue(id, SettingsDependencies.available(id, promoOnly))
        }
        aiOnly.forEach { id ->
            assertFalse(id, SettingsDependencies.available(id, promoOnly))
        }
    }

    fun `semantic rules custom types and routes follow only the corresponding surface`() {
        val surfaces = listOf(
            FeaturePreferences.COMMENT_SEMANTIC_FILTER_ENABLED to "comments",
            FeaturePreferences.DANMAKU_SEMANTIC_FILTER_ENABLED to "player.danmaku",
            FeaturePreferences.DYNAMIC_SEMANTIC_FILTER_ENABLED to "dynamic",
            FeaturePreferences.VIDEO_SEMANTIC_FILTER_ENABLED to "video"
        )
        surfaces.forEach { (key, prefix) ->
            val settings = ModuleUiSettings.EMPTY.with(key, true)
            surfaces.forEach { (_, other) ->
                listOf("rules", "custom_rules", "source").forEach { suffix ->
                    assertEquals("$other.$suffix", prefix == other,
                        SettingsDependencies.available("$other.semantic_filter.$suffix", settings))
                }
            }
        }
        assertTrue(SettingsDependencies.available(SettingsCatalog.ID_SEMANTIC_JEV_ENDPOINT, ModuleUiSettings.EMPTY))
    }

    fun `dependent settings require their own main feature`() {
        listOf(
            FeaturePreferences.SPONSORBLOCK_ENABLED to "player.sponsorblock.automatic",
            FeaturePreferences.SPONSORBLOCK_ENABLED to "player.sponsorblock.story",
            FeaturePreferences.SPONSORBLOCK_ENABLED to SettingsCatalog.ID_SPONSORBLOCK_SEEKBAR_HIGHLIGHT,
            FeaturePreferences.AI_INSIGHT_ENABLED to "compat.ai_insight.auto_chapters",
            FeaturePreferences.HIDE_MINE_VIP to "mine.vip.space_kept"
        ).forEach { (key, id) ->
            assertFalse(id, SettingsDependencies.available(id, ModuleUiSettings.EMPTY))
            assertTrue(id, SettingsDependencies.available(id, ModuleUiSettings.EMPTY.with(key, true)))
        }
    }

    fun `hiding the entire end screen preserves the separate ad filter choice`() {
        val key = FeaturePreferences.HIDE_PLAYER_END_PAGE_RECOMMEND_AD
        val id = SettingsCatalog.byStorageKey.getValue(key).id
        assertFalse(ModuleUiSettings.EMPTY.bool(key))
        val adFilter = ModuleUiSettings.EMPTY.with(key, true)
        assertTrue(SettingsDependencies.available(id, adFilter))
        val allHidden = adFilter.with(FeaturePreferences.HIDE_PLAYER_END_PAGE_RECOMMEND, true)
        assertFalse(SettingsDependencies.available(id, allHidden))
        assertTrue(allHidden.bool(key))
        assertTrue(SettingsDependencies.available(id, allHidden.with(FeaturePreferences.HIDE_PLAYER_END_PAGE_RECOMMEND, false)))
    }

    fun `guest onboarding skip follows either browsing mode and keeps its saved choice`() {
        val id = "browsing.guest.skip_onboarding"
        val saved = ModuleUiSettings.EMPTY.with(FeaturePreferences.SKIP_GUEST_ONBOARDING, true)
        assertFalse(SettingsDependencies.available(id, saved))
        assertTrue(SettingsDependencies.available(id, saved.with(FeaturePreferences.NO_LOGIN_ENABLED, true)))
        assertTrue(SettingsDependencies.available(id, saved.with(FeaturePreferences.INCOGNITO_ENABLED, true)))
        assertTrue(FeaturePreferences.INCOGNITO_ENABLED in SettingsDependencies.parentKeys)
        assertTrue(saved.bool(FeaturePreferences.SKIP_GUEST_ONBOARDING))
    }

    fun `disabling long press locks its speed while default speed remains independent`() {
        val disabled = ModuleUiSettings.EMPTY.with(FeaturePreferences.PLAYER_DISABLE_LONG_PRESS, true)
        assertTrue(SettingsDependencies.available(SettingsCatalog.ID_PLAYER_LONG_PRESS_SPEED, ModuleUiSettings.EMPTY))
        assertFalse(SettingsDependencies.available(SettingsCatalog.ID_PLAYER_LONG_PRESS_SPEED, disabled))
        assertTrue(SettingsDependencies.available(SettingsCatalog.ID_PLAYER_DEFAULT_SPEED, disabled))
        assertTrue(SettingsDependencies.available(SettingsCatalog.ID_PLAYER_SPEED_MENU, disabled))
    }

    fun `logging uses catalog default and does not clear retained detail level`() {
        assertTrue(SettingsDependencies.available("diagnostics.logging.level", ModuleUiSettings.EMPTY))
        val settings = ModuleUiSettings.EMPTY.with(HookEntry.PREF_LOG_ENABLED, false)
            .with(HookEntry.PREF_LOG_LEVEL, HookEntry.LOG_LEVEL_COMPLETE)
        assertFalse(SettingsDependencies.available("diagnostics.logging.level", settings))
        assertEquals(HookEntry.LOG_LEVEL_COMPLETE, settings.string(HookEntry.PREF_LOG_LEVEL))
    }

    fun `unrelated capabilities remain configurable and malformed values use catalog defaults`() {
        listOf("player.subtitle.ai.enabled", "player.subtitle.style.enabled", "share.mini_program.direct_link",
            "host.home_cards.horizontal_dp", "host.home_cards.vertical_dp", "splash.auto_night.enabled").forEach {
            assertTrue(it, SettingsDependencies.available(it, ModuleUiSettings.EMPTY))
        }
        val wrong = ModuleUiSettings.of { mapOf(FeaturePreferences.PLAYER_FRAME_INTERPOLATION to "true") }
        assertFalse(SettingsDependencies.available("player.frame_interpolation.max_fps", wrong))
    }

    fun `live room element choices require the master switch and retain their selection`() {
        val key = FeaturePreferences.LIVE_ROOM_ELEMENTS_ENABLED
        val selection = FeaturePreferences.LIVE_ROOM_ELEMENTS_HIDDEN
        val id = SettingsCatalog.ID_LIVE_ROOM_ELEMENTS_HIDDEN
        val off = ModuleUiSettings.EMPTY.with(selection, "shopping_cart")
        assertFalse(off.bool(key))
        assertFalse(SettingsDependencies.available(id, off))
        assertTrue(SettingsDependencies.available(id, off.with(key, true)))
        assertEquals("shopping_cart", off.with(key, true).with(key, false).string(selection))
        val parsed = LiveRoomElement.parse("GIFT, unknown, gift,like_count")
        assertEquals(setOf(LiveRoomElement.GIFT, LiveRoomElement.LIKE_COUNT), parsed)
        assertEquals("like_count,gift", LiveRoomElement.encode(parsed))
        assertTrue(LiveRoomElement.parse("").isEmpty())
    }

    fun `player landscape element choices require the master switch and retain their selection`() {
        val key = FeaturePreferences.PLAYER_LANDSCAPE_ELEMENTS_ENABLED
        val selection = FeaturePreferences.PLAYER_LANDSCAPE_ELEMENTS_HIDDEN
        val id = SettingsCatalog.ID_PLAYER_LANDSCAPE_ELEMENTS_HIDDEN
        val off = ModuleUiSettings.EMPTY.with(selection, "side_recommend,danmaku_input")
        assertFalse(off.bool(key))
        assertFalse(SettingsDependencies.available(id, off))
        assertTrue(SettingsDependencies.available(id, off.with(key, true)))
        assertEquals("side_recommend,danmaku_input", off.with(key, true).with(key, false).string(selection))
        val parsed = PlayerLandscapeElement.parse("SHARE, unknown, share,up_follow,danmaku_input")
        assertEquals(
            setOf(
                PlayerLandscapeElement.UP_FOLLOW,
                PlayerLandscapeElement.SHARE,
                PlayerLandscapeElement.DANMAKU_INPUT
            ),
            parsed
        )
        assertEquals("up_follow,share,danmaku_input", PlayerLandscapeElement.encode(parsed))
        assertTrue(PlayerLandscapeElement.parse("").isEmpty())
    }

    fun `player toolbar element choices require the master switch and retain their selection`() {
        val key = FeaturePreferences.PLAYER_TOOLBAR_ELEMENTS_ENABLED
        val selection = FeaturePreferences.PLAYER_TOOLBAR_ELEMENTS_HIDDEN
        val id = SettingsCatalog.ID_PLAYER_TOOLBAR_ELEMENTS_HIDDEN
        val off = ModuleUiSettings.EMPTY.with(selection, "listen,cast_screen")
        assertFalse(off.bool(key))
        assertFalse(SettingsDependencies.available(id, off))
        assertTrue(SettingsDependencies.available(id, off.with(key, true)))
        assertEquals("listen,cast_screen", off.with(key, true).with(key, false).string(selection))
        val parsed = PlayerToolbarElement.parse("CAST_SCREEN, unknown, cast_screen, listen, home")
        assertEquals(
            setOf(
                PlayerToolbarElement.LISTEN,
                PlayerToolbarElement.CAST_SCREEN,
                PlayerToolbarElement.HOME
            ),
            parsed
        )
        assertEquals("listen,cast_screen,home", PlayerToolbarElement.encode(parsed))
        assertTrue(PlayerToolbarElement.parse("").isEmpty())
    }

    fun `player auto hdr options follow only its own switch and retain saved choices`() {
        val enabledKey = FeaturePreferences.PLAYER_AUTO_HDR
        val scopeKey = FeaturePreferences.PLAYER_AUTO_HDR_SCOPE
        val strengthKey = FeaturePreferences.PLAYER_AUTO_HDR_STRENGTH
        val children = listOf(
            SettingsCatalog.ID_PLAYER_AUTO_HDR_SCOPE,
            SettingsCatalog.ID_PLAYER_AUTO_HDR_STRENGTH
        )
        val savedOff = ModuleUiSettings.EMPTY
            .with(scopeKey, "all")
            .with(strengthKey, "vivid")
        assertFalse(savedOff.bool(enabledKey))
        assertTrue(SettingsDependencies.available(SettingsCatalog.ID_PLAYER_AUTO_HDR, savedOff))
        children.forEach { assertFalse(it, SettingsDependencies.available(it, savedOff)) }

        val on = savedOff.with(enabledKey, true)
        children.forEach { assertTrue(it, SettingsDependencies.available(it, on)) }
        assertEquals("all", on.with(enabledKey, false).string(scopeKey))
        assertEquals("vivid", on.with(enabledKey, false).string(strengthKey))

        val neighborOn = savedOff
            .with(FeaturePreferences.PLAYER_SUPER_RESOLUTION, true)
            .with(FeaturePreferences.PLAYER_FRAME_INTERPOLATION, true)
        children.forEach { assertFalse(it, SettingsDependencies.available(it, neighborOn)) }
        assertFalse(SettingsDependencies.available(SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION_QUALITY, on))
        assertFalse(SettingsDependencies.available(SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION_MODE, on))
    }

    fun `host perf switches remain independent without a master lock`() {
        val hostPerfIds = listOf(
            SettingsCatalog.ID_HOST_PERF_IDLE_RENDER,
            SettingsCatalog.ID_HOST_PERF_CHRONOS,
            SettingsCatalog.ID_HOST_PERF_LAZY_PROCESS,
            SettingsCatalog.ID_HOST_PERF_RUNTIME_TRIM
        )
        val powerSavingOff = ModuleUiSettings.EMPTY.with(FeaturePreferences.HOST_UI_POWER_SAVING, false)
        hostPerfIds.forEach { id ->
            assertTrue(id, SettingsDependencies.available(id, ModuleUiSettings.EMPTY))
            assertTrue(id, SettingsDependencies.available(id, powerSavingOff))
            assertFalse(id, id in SettingsDependencies.requirements)
        }
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (SettingsDependenciesTest) -> Unit) {
            val s = SettingsDependenciesTest()
            block(s)
        }
        runIsolated { s -> s.`live room element choices require the master switch and retain their selection`() }
        runIsolated { s -> s.`player landscape element choices require the master switch and retain their selection`() }
        runIsolated { s -> s.`player toolbar element choices require the master switch and retain their selection`() }
        runIsolated { s -> s.`player auto hdr options follow only its own switch and retain saved choices`() }
        runIsolated { s -> s.`host perf switches remain independent without a master lock`() }
        runIsolated { s -> s.`mine dimming follows the capsule without discarding a disabled choice`() }
        runIsolated { s -> s.`every preference dependency uses real catalog identities and boolean parents`() }
        runIsolated { s -> s.`frame options lock while off and restore without discarding saved values`() }
        runIsolated { s -> s.`forced interpolation backend requires both main switch and force mode while keeping saved choice`() }
        runIsolated { s -> s.`each filter editor follows its own switch instead of neighbouring filters`() }
        runIsolated { s -> s.`ai comment filter options follow only its own switch and keep saved choices`() }
        runIsolated { s -> s.`promo comment filter unlocks shared model sensitivity and whitelist while keeping ai-only rules locked`() }
        runIsolated { s -> s.`semantic rules custom types and routes follow only the corresponding surface`() }
        runIsolated { s -> s.`dependent settings require their own main feature`() }
        runIsolated { s -> s.`hiding the entire end screen preserves the separate ad filter choice`() }
        runIsolated { s -> s.`guest onboarding skip follows either browsing mode and keeps its saved choice`() }
        runIsolated { s -> s.`disabling long press locks its speed while default speed remains independent`() }
        runIsolated { s -> s.`logging uses catalog default and does not clear retained detail level`() }
        runIsolated { s -> s.`unrelated capabilities remain configurable and malformed values use catalog defaults`() }
    }
}

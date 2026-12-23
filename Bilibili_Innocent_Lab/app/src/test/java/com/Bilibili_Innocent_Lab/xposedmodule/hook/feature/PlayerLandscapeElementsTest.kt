// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticCapabilityCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticFeatureCategory
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticFeatureRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.ImportEffect
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingValue
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SettingsActionCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SettingsUiCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerLandscapeElementsTest {

    @Test
    fun `codec preserves canonical order, deduplicates, and ignores unknown ids`() {
        assertEquals(16, PlayerLandscapeElement.entries.size)
        val parsed = PlayerLandscapeElement.parse(
            "DANMAKU_INPUT, unknown_item, coin, UP_FOLLOW, coin, screen_lock, favorite, online_count"
        )
        assertEquals(
            setOf(
                PlayerLandscapeElement.UP_FOLLOW,
                PlayerLandscapeElement.COIN,
                PlayerLandscapeElement.SCREEN_LOCK,
                PlayerLandscapeElement.DANMAKU_INPUT,
                PlayerLandscapeElement.FAVORITE,
                PlayerLandscapeElement.ONLINE_COUNT
            ),
            parsed
        )
        assertEquals(
            "up_follow,coin,screen_lock,danmaku_input,favorite,online_count",
            PlayerLandscapeElement.encode(parsed)
        )
        assertEquals(
            "up_follow,coin,screen_lock,danmaku_input,favorite,online_count",
            PlayerLandscapeElement.normalize("danmaku_input,up_follow,bad,coin,screen_lock,online_count,favorite")
        )
        assertTrue(PlayerLandscapeElement.parse("").isEmpty())
    }

    @Test
    fun `every element has concrete landscape targets and safety guards`() {
        val coveredElements = PlayerLandscapeControlTargets.targets.mapTo(mutableSetOf()) { it.element }
        assertEquals(PlayerLandscapeElement.entries.toSet(), coveredElements)

        // 弹幕输入框本体必须走 View.INVISIBLE 以保持底栏 ConstraintLayout/LinearLayout 链路与间距，
        // 内嵌热词推荐胶囊走 View.GONE。
        val danmakuTargets = PlayerLandscapeControlTargets.targets.filter {
            it.element == PlayerLandscapeElement.DANMAKU_INPUT
        }
        assertTrue(
            danmakuTargets.any {
                it.viewId == "bbplayer_fullscreen_dminput" && it.hiddenVisibility == View.INVISIBLE
            }
        )
        assertTrue(
            danmakuTargets.any {
                it.className == "com.bilibili.playerbizcommon.widget.control.PlayerDanmakuSendWidget" &&
                    it.hiddenVisibility == View.INVISIBLE
            }
        )
        assertTrue(
            danmakuTargets.any {
                it.viewId == "bbplayer_fullscreen_dmrecommend" && it.hiddenVisibility == View.GONE
            }
        )

        // 锁屏目标必须全部带解锁按钮保护，且解锁按钮与更多/弹幕开关设置位于保护列表。
        val lockTargets = PlayerLandscapeControlTargets.targets.filter {
            it.element == PlayerLandscapeElement.SCREEN_LOCK
        }
        assertEquals(2, lockTargets.size)
        assertTrue(
            PlayerLandscapeControlTargets.PROTECTED_VIEW_IDS.containsAll(
                listOf(
                    "bbplayer_fullscreen_playersetting",
                    "bbplayer_fullscreen_dmswitch",
                    "bbplayer_fullscreen_dmsetting",
                    "bbplayer_fullscreen_lockscreen_off_left",
                    "bbplayer_fullscreen_lockscreen_off_right"
                )
            )
        )
        assertTrue(
            PlayerLandscapeControlTargets.targets.none { target ->
                target.viewId in PlayerLandscapeControlTargets.PROTECTED_VIEW_IDS
            }
        )

        // 三连区可包装的顶部操作按钮必须启用 wrapper 提升，防止留下空白框和残留数字。
        listOf(
            PlayerLandscapeElement.LIKE,
            PlayerLandscapeElement.DISLIKE,
            PlayerLandscapeElement.COIN,
            PlayerLandscapeElement.CHARGE,
            PlayerLandscapeElement.FAVORITE
        ).forEach { element ->
            assertTrue(
                "$element should lift GeminiLandscapeTripleWrapperWidget",
                PlayerLandscapeControlTargets.targets.any { it.element == element && it.liftTripleWrapper }
            )
        }
    }

    @Test
    fun `settings catalog, navigation descriptors, and diagnostics leaves stay aligned`() {
        val enabledSpec = requireNotNull(SettingsCatalog.byId[SettingsCatalog.ID_PLAYER_LANDSCAPE_ELEMENTS_ENABLED])
        val hiddenSpec = requireNotNull(SettingsCatalog.byId[SettingsCatalog.ID_PLAYER_LANDSCAPE_ELEMENTS_HIDDEN])
        assertEquals(FeaturePreferences.PLAYER_LANDSCAPE_ELEMENTS_ENABLED, enabledSpec.storageKey)
        assertEquals(FeaturePreferences.PLAYER_LANDSCAPE_ELEMENTS_HIDDEN, hiddenSpec.storageKey)
        assertEquals(SettingValue.Bool(false), enabledSpec.defaultValue)
        assertEquals(SettingValue.Text(""), hiddenSpec.defaultValue)
        assertEquals(92, enabledSpec.introducedCatalogVersion)
        assertEquals(92, hiddenSpec.introducedCatalogVersion)
        assertTrue(ImportEffect.RESTART_BILIBILI in enabledSpec.effects)
        assertTrue(ImportEffect.RESTART_BILIBILI in hiddenSpec.effects)

        assertTrue(
            SettingsUiCatalog.descriptors().any {
                it.id == SettingsCatalog.ID_PLAYER_LANDSCAPE_ELEMENTS_ENABLED &&
                    it.page == 1 &&
                    it.section == "PURIFICATION_ADVANCED"
            }
        )
        assertTrue(
            SettingsActionCatalog.descriptors().any {
                it.id == SettingsCatalog.ID_PLAYER_LANDSCAPE_ELEMENTS_HIDDEN &&
                    it.page == 1 &&
                    it.section == "PURIFICATION_ADVANCED"
            }
        )

        val descriptor = requireNotNull(
            DiagnosticFeatureRegistry.descriptorOrNull(PlayerLandscapeElementsFeatureInstaller.ID)
        )
        assertEquals(DiagnosticFeatureCategory.PLAYER_AND_DETAIL, descriptor.category)
        assertTrue(descriptor.runtimeEvidenceExpected)
        assertTrue(PlayerLandscapeElementsFeatureInstaller.ID in DiagnosticCapabilityCatalog.splitParents)

        val added = DiagnosticCapabilityCatalog.definitions.filter {
            it.parentId == PlayerLandscapeElementsFeatureInstaller.ID && it.introducedCatalogVersion == 48
        }
        val legacyLandscapeIds = listOf(
            PlayerLandscapeElement.UP_FOLLOW,
            PlayerLandscapeElement.LIKE,
            PlayerLandscapeElement.DISLIKE,
            PlayerLandscapeElement.COIN,
            PlayerLandscapeElement.CHARGE,
            PlayerLandscapeElement.SHARE,
            PlayerLandscapeElement.SCREENSHOT,
            PlayerLandscapeElement.SCREEN_LOCK,
            PlayerLandscapeElement.SIDE_RECOMMEND,
            PlayerLandscapeElement.DANMAKU_INPUT
        ).map { it.capabilityId }.toSet()
        assertEquals(legacyLandscapeIds, added.map { it.id }.toSet())
        val added54 = DiagnosticCapabilityCatalog.definitions.filter {
            it.parentId == PlayerLandscapeElementsFeatureInstaller.ID && it.introducedCatalogVersion == 54
        }
        val expectedNewIds = listOf(
            PlayerLandscapeElement.FAVORITE,
            PlayerLandscapeElement.ONLINE_COUNT,
            PlayerLandscapeElement.COMMENT,
            PlayerLandscapeElement.BGM,
            PlayerLandscapeElement.WATCH_POINT,
            PlayerLandscapeElement.BATTERY_TIME
        ).map { it.capabilityId }.toSet()
        assertEquals(expectedNewIds, added54.map { it.id }.toSet())
        (added + added54).forEach { leaf ->
            assertEquals(PlayerLandscapeElementsFeatureInstaller.ID, leaf.parentId)
            assertEquals(
                setOf(
                    SettingsCatalog.ID_PLAYER_LANDSCAPE_ELEMENTS_ENABLED,
                    SettingsCatalog.ID_PLAYER_LANDSCAPE_ELEMENTS_HIDDEN
                ),
                leaf.settingIds
            )
            assertNotNull(DiagnosticFeatureRegistry.titleResId(leaf.id))
            assertFalse(leaf.id in DiagnosticCapabilityCatalog.splitParents)
        }
    }
}

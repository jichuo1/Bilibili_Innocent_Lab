// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner
import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapterContract
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptDomain
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptDomainCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptPlanCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PointFamily
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog.CoreFeatureConflictCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog.FeatureLocatorOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog.FeatureSuspensionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 0 基线冻结契约：
 * 1. 冻结 29 个 [PointFamily]、14 个 [AdaptDomain]、定位依赖闭包与 37 条 Reader 归属；
 * 2. 冻结全仓底层 Hook 入口仅收口于白名单基础设施，业务安装器不得绕过注册直接调框架 `hook()`；
 * 3. 冻结 [CoreFeatureConflictCatalog] 中的安全禁止边界与 `HOT_GATE` 试点集合。
 */
class PluginBaselineFreezeContractTest {

    private data class FamilyGolden(
        val family: PointFamily,
        val key: String,
        val domain: AdaptDomain,
        val dependsOn: Set<PointFamily> = emptySet(),
        val always: Boolean = false
    )

    @Test
    fun pointFamiliesDomainsAndAdaptPlanReadersMatchFrozenGolden() {
        val frozenDomains = listOf(
            "update", "player_quality", "player_speed", "player_ui", "comment",
            "home_feed", "home_chrome", "detail_relate", "follow_page", "mine",
            "splash", "kmp_wire", "privacy_compat", "host_perf"
        )
        assertEquals(frozenDomains, AdaptDomain.entries.map { it.key })
        assertEquals(frozenDomains.toSet(), VersionAdapterContract.DOMAIN_RULE_VERSIONS.keys)

        val expectedFamilies = listOf(
            FamilyGolden(PointFamily.COMMENT_LOW, "low", AdaptDomain.COMMENT, always = true),
            FamilyGolden(PointFamily.COMMENT_HIGH, "high", AdaptDomain.COMMENT, always = true),
            FamilyGolden(PointFamily.MINE_ENTRY, "mine", AdaptDomain.MINE, always = true),
            FamilyGolden(PointFamily.PAUSE, "pause", AdaptDomain.PLAYER_UI),
            FamilyGolden(PointFamily.BANNER, "banner", AdaptDomain.HOME_FEED),
            FamilyGolden(PointFamily.HOME_TOP_BAR, "home_top", AdaptDomain.HOME_FEED, always = true),
            FamilyGolden(PointFamily.MINE_VIP, "mine_vip", AdaptDomain.MINE),
            FamilyGolden(PointFamily.BLOCK_UPDATE, "block_update", AdaptDomain.UPDATE),
            FamilyGolden(PointFamily.DYNAMIC_TABS, "dynamic_tabs", AdaptDomain.HOME_FEED),
            FamilyGolden(PointFamily.FULL_NUMBERS, "full_numbers", AdaptDomain.HOME_FEED),
            FamilyGolden(PointFamily.PLAYER_PORTRAIT, "player_portrait", AdaptDomain.PLAYER_UI),
            FamilyGolden(PointFamily.PLAYER_INTERACTIVE_OVERLAYS, "player_interactive_overlays", AdaptDomain.PLAYER_UI),
            FamilyGolden(PointFamily.PGC_AUTO_ACTIVITY_POPUP, "pgc_auto_activity_popup", AdaptDomain.PLAYER_UI),
            FamilyGolden(PointFamily.PLAYER_STATUS_BAR, "player_status_bar", AdaptDomain.PLAYER_UI),
            FamilyGolden(PointFamily.HOME_RECOMMEND_FEED, "home_recommend_feed", AdaptDomain.HOME_FEED),
            FamilyGolden(PointFamily.VIDEO_RELATE, "video_relate", AdaptDomain.DETAIL_RELATE),
            FamilyGolden(PointFamily.HOME_TABS, "home_tabs", AdaptDomain.HOME_FEED, always = true),
            FamilyGolden(PointFamily.HOME_COMPONENTS, "home_components", AdaptDomain.HOME_FEED, always = true),
            FamilyGolden(
                PointFamily.MINE_COMPONENTS,
                "mine_components",
                AdaptDomain.MINE,
                dependsOn = setOf(PointFamily.MINE_ENTRY),
                always = true
            ),
            FamilyGolden(PointFamily.MINE_ACCOUNT_MINE, "mine_account_mine", AdaptDomain.MINE, always = true),
            FamilyGolden(PointFamily.STORY_FEED, "story_feed", AdaptDomain.HOME_FEED),
            FamilyGolden(PointFamily.BOTTOM_BAR, "bottom_bar", AdaptDomain.HOME_CHROME, always = true),
            FamilyGolden(PointFamily.PLAYER_QUALITY, "player_quality", AdaptDomain.PLAYER_QUALITY),
            FamilyGolden(PointFamily.TEENAGERS_MODE, "teenagers_mode", AdaptDomain.PRIVACY_COMPAT),
            FamilyGolden(PointFamily.COMMENT_PURIFY, "comment_purify", AdaptDomain.COMMENT),
            FamilyGolden(PointFamily.COMMENT_FILTER, "comment_filter", AdaptDomain.COMMENT),
            FamilyGolden(PointFamily.COMMENT_TOPOLOGY, "comment_topology", AdaptDomain.COMMENT),
            FamilyGolden(PointFamily.COMMENT_SECTION, "comment_section", AdaptDomain.COMMENT),
            FamilyGolden(PointFamily.SPLASH_ADS, "splash_ads", AdaptDomain.SPLASH)
        )

        assertEquals(29, PointFamily.entries.size)
        assertEquals(expectedFamilies.map { it.family }, PointFamily.entries)
        assertEquals(expectedFamilies.size, AdaptPlanCatalog.specs.size)

        for (golden in expectedFamilies) {
            assertEquals("key mismatch for ${golden.family}", golden.key, golden.family.key)
            assertEquals("domain mismatch for ${golden.family}", golden.domain, AdaptDomainCatalog.domainOf(golden.family))
            val spec = AdaptPlanCatalog.spec(golden.family)
            assertNotNull("Missing AdaptPlanCatalog.Spec for ${golden.family}", spec)
            assertEquals("dependsOn mismatch for ${golden.family}", golden.dependsOn, spec!!.dependsOn)
            assertEquals("always mismatch for ${golden.family}", golden.always, spec.always)
        }

        assertEquals(
            expectedFamilies.filter { it.always }.mapTo(linkedSetOf()) { it.family },
            AdaptPlanCatalog.alwaysFamilies
        )

        val expectedReadersByFamily = mapOf(
            PointFamily.COMMENT_LOW to listOf("free_copy.comment", "CommentTopologyFeatureInstaller.lowBindPoint"),
            PointFamily.COMMENT_HIGH to listOf("free_copy.comment", "CommentTopologyFeatureInstaller.highBindPoint"),
            PointFamily.MINE_ENTRY to listOf("MineComponentFilterFeatureInstaller"),
            PointFamily.PAUSE to listOf("PausedAdFeatureInstaller"),
            PointFamily.BANNER to listOf("HomeBannerFeatureInstaller"),
            PointFamily.HOME_TOP_BAR to listOf(
                "HomeTabFilterFeatureInstaller.centering",
                "HomeTopBarFeatureInstaller",
                "HostTopBarFxFeatureInstaller"
            ),
            PointFamily.MINE_VIP to listOf("MineVipFeatureInstaller"),
            PointFamily.BLOCK_UPDATE to listOf("BlockUpdateFeatureInstaller"),
            PointFamily.DYNAMIC_TABS to listOf("DynamicTabsFeatureInstaller"),
            PointFamily.FULL_NUMBERS to listOf("FullNumberFeatureInstaller"),
            PointFamily.PLAYER_PORTRAIT to listOf("PlayerPortraitFeatureInstaller"),
            PointFamily.PLAYER_INTERACTIVE_OVERLAYS to listOf("PlayerInteractiveOverlayFeatureInstaller"),
            PointFamily.PGC_AUTO_ACTIVITY_POPUP to listOf("PgcAutoActivityPopupFeatureInstaller"),
            PointFamily.PLAYER_STATUS_BAR to listOf("PlayerStatusBarFeatureInstaller"),
            PointFamily.HOME_RECOMMEND_FEED to listOf(
                "HomeVerticalDetailFeatureInstaller",
                "HomeRecommendPurifyFeatureInstaller",
                "SectionPickFeatureInstaller"
            ),
            PointFamily.VIDEO_RELATE to listOf("VideoRelateFilterFeatureInstaller", "SectionPickFeatureInstaller"),
            PointFamily.HOME_TABS to listOf("HomeTabFilterFeatureInstaller"),
            PointFamily.HOME_COMPONENTS to listOf("HomeComponentFilterFeatureInstaller"),
            PointFamily.MINE_COMPONENTS to listOf("MineComponentFilterFeatureInstaller"),
            PointFamily.MINE_ACCOUNT_MINE to listOf("MineComponentFilterFeatureInstaller"),
            PointFamily.STORY_FEED to listOf("StoryPurifyFeatureInstaller"),
            PointFamily.BOTTOM_BAR to listOf("BottomBarFeatureInstaller", "HostBottomBarFxFeatureInstaller"),
            PointFamily.PLAYER_QUALITY to listOf("PlayerQualityFeatureInstaller"),
            PointFamily.TEENAGERS_MODE to listOf("TeenagersModeFeatureInstaller"),
            PointFamily.COMMENT_PURIFY to listOf("CommentPurifyFeatureInstaller"),
            PointFamily.COMMENT_FILTER to listOf("CommentFilterFeatureInstaller"),
            PointFamily.COMMENT_TOPOLOGY to listOf("CommentTopologyFeatureInstaller"),
            PointFamily.COMMENT_SECTION to listOf("CommentSectionFeatureInstaller"),
            PointFamily.SPLASH_ADS to listOf("SplashAdFeatureInstaller")
        )
        assertEquals(37, AdaptPlanCatalog.specs.sumOf { it.readers.size })
        for ((family, expectedInstallers) in expectedReadersByFamily) {
            assertEquals(
                "readers mismatch for $family",
                expectedInstallers,
                AdaptPlanCatalog.spec(family)!!.readers.map { it.installer }
            )
        }
    }

    @Test
    fun rawHookEntryPointsStayBoundedAndFeatureConflictCatalogEnforcesBoundaries() {
        val allSources = SourceContract.allMainKotlinSources()
        val rawModuleHookFiles = allSources.filter { (_, raw) ->
            KotlinSourceScanner.code(raw).contains("module.hook(")
        }.map { it.first }
        assertEquals(
            "Direct module.hook(...) must remain exclusively encapsulated inside ModernHookRuntime.kt",
            listOf("hook/modern/ModernHookRuntime.kt"),
            rawModuleHookFiles
        )

        val directRuntimeInstallAllowlist = setOf(
            "hook/HookEntry.kt",
            "hook/RoamingCompatHook.kt",
            "hook/roaming/NPatchRoamingCache.kt",
            "plugin/runtime/HostPluginCoordinator.kt"
        )
        val runtimeInstallFiles = allSources.filter { (_, raw) ->
            val code = KotlinSourceScanner.code(raw)
            Regex("""\b(?:modernRuntime|runtime)\.install\(""").containsMatchIn(code)
        }.map { it.first }.toSet()
        assertEquals(
            "Only central runtime/roaming hosts may invoke runtime.install directly; features must go through HookRegistrar",
            directRuntimeInstallAllowlist,
            runtimeInstallFiles
        )

        assertEquals(
            setOf(
                "free_copy.comment",
                "free_copy.description",
                "danmaku.vip_gradient_purify",
                CoreFeatureConflictCatalog.COMMENT_AI_RULE
            ),
            CoreFeatureConflictCatalog.hotGatePilotIds()
        )
        val expectedForbidden = setOf(
            "core.terms_admission",
            "core.publication_authority",
            "core.plugin_signature_digest",
            "core.plugin_revocation",
            "core.plugin_management",
            "core.diagnostics_and_ledger",
            "core.credentials_and_agent_bridge",
            "core.privacy_security_defaults"
        )
        assertEquals(expectedForbidden, CoreFeatureConflictCatalog.forbiddenIds())
        for (id in expectedForbidden) {
            assertEquals(FeatureSuspensionMode.FORBIDDEN, CoreFeatureConflictCatalog.spec(id)?.mode)
            assertTrue(CoreFeatureConflictCatalog.isForbidden(id))
            assertFalse(CoreFeatureConflictCatalog.isHotGatePilot(id))
        }
        assertTrue(CoreFeatureConflictCatalog.isForbidden("unknown.arbitrary.key"))
        assertTrue(CoreFeatureConflictCatalog.byMode(FeatureSuspensionMode.COLD_ONLY).size >= 30)

        val srSpec = CoreFeatureConflictCatalog.spec("player.super_resolution")
        assertNotNull("Missing conflict catalog spec for player.super_resolution", srSpec)
        assertEquals("player_ui", srSpec!!.domainKey)
        assertEquals(FeatureSuspensionMode.COLD_ONLY, srSpec.mode)
        assertEquals(FeatureLocatorOrigin.DIRECT_LOCATOR, srSpec.locatorOrigin)

        val hdrSpec = CoreFeatureConflictCatalog.spec("player.auto_hdr")
        assertNotNull("Missing conflict catalog spec for player.auto_hdr", hdrSpec)
        assertEquals("player_ui", hdrSpec!!.domainKey)
        assertEquals(FeatureSuspensionMode.COLD_ONLY, hdrSpec.mode)
        assertEquals(FeatureLocatorOrigin.DIRECT_LOCATOR, hdrSpec.locatorOrigin)

        val hostPerfOrigins = mapOf(
            "host_perf.idle_render" to FeatureLocatorOrigin.DIRECT_LOCATOR,
            "host_perf.chronos" to FeatureLocatorOrigin.DIRECT_LOCATOR,
            "host_perf.lazy_process" to FeatureLocatorOrigin.OUTSIDE_PLAN,
            "host_perf.runtime_trim" to FeatureLocatorOrigin.OUTSIDE_PLAN
        )
        for ((id, expectedOrigin) in hostPerfOrigins) {
            val spec = CoreFeatureConflictCatalog.spec(id)
            assertNotNull("Missing conflict catalog spec for $id", spec)
            assertEquals("domainKey mismatch for $id", "host_perf", spec!!.domainKey)
            assertEquals("mode mismatch for $id", FeatureSuspensionMode.COLD_ONLY, spec.mode)
            assertEquals("origin mismatch for $id", expectedOrigin, spec.locatorOrigin)
        }
    }
}

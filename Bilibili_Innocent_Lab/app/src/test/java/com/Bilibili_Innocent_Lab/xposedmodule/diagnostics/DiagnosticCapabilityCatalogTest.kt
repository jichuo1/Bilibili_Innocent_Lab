package com.Bilibili_Innocent_Lab.xposedmodule.diagnostics

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostRuntimeDiagnosticsCodec
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostRuntimeDiagnosticsSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostRuntimeFeatureEvidence
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostFeatureInstallState
import com.Bilibili_Innocent_Lab.xposedmodule.telemetry.TelemetryPayloadCodec
import com.Bilibili_Innocent_Lab.xposedmodule.telemetry.TelemetryIdentity
import com.Bilibili_Innocent_Lab.xposedmodule.telemetry.TelemetryEncodingEnvironment
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DiagnosticCapabilityCatalogTest {
    fun `v59 player auto hdr leaf covers all three settings without invented runtime evidence`() {
        assertTrue(DiagnosticCapabilityCatalog.VERSION >= 59)
        assertTrue(
            "Server MAX_FEATURES hard cap is 256; found ${DiagnosticCapabilityCatalog.leafIds.size}",
            DiagnosticCapabilityCatalog.leafIds.size <= 256
        )
        assertEquals(252, DiagnosticCapabilityCatalog.leafIds.size)
        val added = DiagnosticCapabilityCatalog.definitions.filter { it.introducedCatalogVersion == 59 }
        assertEquals(setOf("player_auto_hdr"), added.map { it.id }.toSet())
        val leaf = added.single()
        assertEquals("player_capabilities", leaf.parentId)
        assertEquals(
            setOf(
                SettingsCatalog.ID_PLAYER_AUTO_HDR,
                SettingsCatalog.ID_PLAYER_AUTO_HDR_SCOPE,
                SettingsCatalog.ID_PLAYER_AUTO_HDR_STRENGTH
            ),
            leaf.settingIds
        )
        assertEquals(SettingsCatalog.byId.getValue(SettingsCatalog.ID_PLAYER_AUTO_HDR).labelRes, leaf.labelRes)
        assertEquals(0, DiagnosticCapabilityCatalog.runtimeSupport(leaf.id))
        assertFalse(leaf.id in DiagnosticCapabilityCatalog.splitParents)
        val descriptor = DiagnosticFeatureRegistry.descriptorOrNull(leaf.id)
        assertNotNull(descriptor)
        assertFalse(descriptor!!.runtimeEvidenceExpected)
    }

    fun `v58 host perf capabilities are four independent self-parent leaves within server budget`() {
        assertTrue(DiagnosticCapabilityCatalog.VERSION >= 58)
        assertTrue(
            "Server MAX_FEATURES hard cap is 256; found ${DiagnosticCapabilityCatalog.leafIds.size}",
            DiagnosticCapabilityCatalog.leafIds.size <= 256
        )
        val expected = mapOf(
            "host_perf_idle_render" to SettingsCatalog.ID_HOST_PERF_IDLE_RENDER,
            "host_perf_chronos" to SettingsCatalog.ID_HOST_PERF_CHRONOS,
            "host_perf_lazy_process" to SettingsCatalog.ID_HOST_PERF_LAZY_PROCESS,
            "host_perf_runtime_trim" to SettingsCatalog.ID_HOST_PERF_RUNTIME_TRIM
        )
        val added = DiagnosticCapabilityCatalog.definitions.filter { it.introducedCatalogVersion == 58 }
        assertEquals(expected.keys, added.map { it.id }.toSet())
        expected.forEach { (capabilityId, settingId) ->
            val leaf = DiagnosticCapabilityCatalog.byId.getValue(capabilityId)
            assertEquals(capabilityId, leaf.parentId)
            assertEquals(setOf(settingId), leaf.settingIds)
            assertEquals(SettingsCatalog.byId.getValue(settingId).labelRes, leaf.labelRes)
            assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(capabilityId))
            assertFalse(capabilityId in DiagnosticCapabilityCatalog.splitParents)
            val descriptor = requireNotNull(DiagnosticFeatureRegistry.descriptorOrNull(capabilityId))
            assertEquals(DiagnosticFeatureCategory.GENERAL, descriptor.category)
            assertTrue(descriptor.runtimeEvidenceExpected)
        }
    }

    fun `v57 player super resolution leaf covers all three settings without invented runtime evidence`() {
        assertTrue(DiagnosticCapabilityCatalog.VERSION >= 57)
        val added = DiagnosticCapabilityCatalog.definitions.filter { it.introducedCatalogVersion == 57 }
        assertEquals(setOf("player_super_resolution"), added.map { it.id }.toSet())
        val leaf = added.single()
        assertEquals("player_capabilities", leaf.parentId)
        assertEquals(
            setOf(
                SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION,
                SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION_QUALITY,
                SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION_MODE
            ),
            leaf.settingIds
        )
        assertEquals(SettingsCatalog.byId.getValue(SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION).labelRes, leaf.labelRes)
        assertEquals(0, DiagnosticCapabilityCatalog.runtimeSupport(leaf.id))
        val descriptor = requireNotNull(DiagnosticFeatureRegistry.descriptorOrNull(leaf.id))
        assertEquals(DiagnosticFeatureCategory.PLAYER_AND_DETAIL, descriptor.category)
        assertFalse(descriptor.runtimeEvidenceExpected)
    }

    fun `v56 live offline redirect and auto expand leaves are independent self-parent capabilities`() {
        assertTrue(DiagnosticCapabilityCatalog.VERSION >= 56)
        val added = DiagnosticCapabilityCatalog.definitions.filter { it.introducedCatalogVersion == 56 }
        assertEquals(
            setOf("live_block_offline_auto_redirect", "comment_auto_expand", "detail_auto_expand"),
            added.map { it.id }.toSet()
        )
        val liveLeaf = DiagnosticCapabilityCatalog.byId.getValue("live_block_offline_auto_redirect")
        assertEquals("live_block_offline_auto_redirect", liveLeaf.parentId)
        assertEquals(setOf(SettingsCatalog.ID_LIVE_BLOCK_OFFLINE_AUTO_REDIRECT), liveLeaf.settingIds)
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(liveLeaf.id))
        assertFalse(liveLeaf.id in DiagnosticCapabilityCatalog.splitParents)
        val liveDescriptor = requireNotNull(DiagnosticFeatureRegistry.descriptorOrNull("live_block_offline_auto_redirect"))
        assertEquals(DiagnosticFeatureCategory.PLAYER_AND_DETAIL, liveDescriptor.category)
        assertTrue(liveDescriptor.runtimeEvidenceExpected)

        val commentLeaf = DiagnosticCapabilityCatalog.byId.getValue("comment_auto_expand")
        assertEquals("comment_auto_expand", commentLeaf.parentId)
        assertEquals(setOf(SettingsCatalog.ID_COMMENT_AUTO_EXPAND), commentLeaf.settingIds)
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(commentLeaf.id))
        assertFalse(commentLeaf.id in DiagnosticCapabilityCatalog.splitParents)
        val commentDescriptor = requireNotNull(DiagnosticFeatureRegistry.descriptorOrNull("comment_auto_expand"))
        assertEquals(DiagnosticFeatureCategory.COMMENTS, commentDescriptor.category)
        assertTrue(commentDescriptor.runtimeEvidenceExpected)

        val detailLeaf = DiagnosticCapabilityCatalog.byId.getValue("detail_auto_expand")
        assertEquals("detail_auto_expand", detailLeaf.parentId)
        assertEquals(setOf(SettingsCatalog.ID_DETAIL_AUTO_EXPAND), detailLeaf.settingIds)
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(detailLeaf.id))
        assertFalse(detailLeaf.id in DiagnosticCapabilityCatalog.splitParents)
        val detailDescriptor = requireNotNull(DiagnosticFeatureRegistry.descriptorOrNull("detail_auto_expand"))
        assertEquals(DiagnosticFeatureCategory.PLAYER_AND_DETAIL, detailDescriptor.category)
        assertTrue(detailDescriptor.runtimeEvidenceExpected)
    }

    fun `v55 comment promo filter is an independent capability under comment_filter`() {
        assertTrue(DiagnosticCapabilityCatalog.VERSION >= 55)
        val added = DiagnosticCapabilityCatalog.definitions.filter { it.introducedCatalogVersion == 55 }
        assertEquals(setOf("comments_promo_filter_enabled"), added.map { it.id }.toSet())
        val leaf = added.single()
        assertEquals("comment_filter", leaf.parentId)
        assertEquals(setOf(SettingsCatalog.ID_COMMENT_PROMO_FILTER), leaf.settingIds)
        assertEquals(
            SettingsCatalog.byId.getValue(SettingsCatalog.ID_COMMENT_PROMO_FILTER).labelRes,
            leaf.labelRes
        )
        assertEquals(
            DiagnosticCapabilityCatalog.runtimeSupport("comments_fish_filter_enabled"),
            DiagnosticCapabilityCatalog.runtimeSupport(leaf.id)
        )
    }

    fun `v54 live pip player toolbar landscape extension and comment actions are independent capabilities`() {
        assertTrue(DiagnosticCapabilityCatalog.VERSION >= 54)
        val added = DiagnosticCapabilityCatalog.definitions.filter { it.introducedCatalogVersion == 54 }
        assertEquals(
            setOf(
                "live_pip_edge_hide",
                "player_toolbar_element_listen",
                "player_toolbar_element_cast_screen",
                "player_toolbar_element_home",
                "player_toolbar_element_mini_player",
                "player_landscape_element_favorite",
                "player_landscape_element_online_count",
                "player_landscape_element_comment",
                "player_landscape_element_bgm",
                "player_landscape_element_watch_point",
                "player_landscape_element_battery_time",
                "comments_dislike_auto_fold_disabled",
                "comments_report_default_unblock_enabled"
            ),
            added.map { it.id }.toSet()
        )
        val liveLeaf = DiagnosticCapabilityCatalog.byId.getValue("live_pip_edge_hide")
        assertEquals("live_pip_edge_hide", liveLeaf.parentId)
        assertEquals(setOf(SettingsCatalog.ID_LIVE_PIP_EDGE_HIDE), liveLeaf.settingIds)
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(liveLeaf.id))
        assertFalse(liveLeaf.id in DiagnosticCapabilityCatalog.splitParents)
        val liveDescriptor = requireNotNull(DiagnosticFeatureRegistry.descriptorOrNull("live_pip_edge_hide"))
        assertEquals(DiagnosticFeatureCategory.PLAYER_AND_DETAIL, liveDescriptor.category)
        assertTrue(liveDescriptor.runtimeEvidenceExpected)

        val foldLeaf = DiagnosticCapabilityCatalog.byId.getValue("comments_dislike_auto_fold_disabled")
        assertEquals("comment_dislike_fold", foldLeaf.parentId)
        assertEquals(setOf(SettingsCatalog.ID_COMMENT_DISLIKE_AUTO_FOLD_DISABLED), foldLeaf.settingIds)
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(foldLeaf.id))
        val foldParent = requireNotNull(DiagnosticFeatureRegistry.descriptorOrNull("comment_dislike_fold"))
        assertEquals(DiagnosticFeatureCategory.COMMENTS, foldParent.category)
        assertTrue(foldParent.runtimeEvidenceExpected)

        val reportLeaf = DiagnosticCapabilityCatalog.byId.getValue("comments_report_default_unblock_enabled")
        assertEquals("comment_report_unblock", reportLeaf.parentId)
        assertEquals(setOf(SettingsCatalog.ID_COMMENT_REPORT_DEFAULT_UNBLOCK), reportLeaf.settingIds)
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(reportLeaf.id))
        val reportParent = requireNotNull(DiagnosticFeatureRegistry.descriptorOrNull("comment_report_unblock"))
        assertEquals(DiagnosticFeatureCategory.COMMENTS, reportParent.category)
        assertTrue(reportParent.runtimeEvidenceExpected)
    }

    fun `vip auto claim leaves are independent v53 general capabilities under vip_auto_claim`() {
        assertTrue(DiagnosticCapabilityCatalog.VERSION >= 53)
        val added = DiagnosticCapabilityCatalog.definitions.filter { it.introducedCatalogVersion == 53 }
        assertEquals(setOf("vip_auto_claim_experience", "vip_auto_claim_bcoin"), added.map { it.id }.toSet())
        assertTrue("vip_auto_claim" in DiagnosticCapabilityCatalog.splitParents)
        assertFalse("vip_auto_claim" in DiagnosticCapabilityCatalog.leafIds)
        val expLeaf = DiagnosticCapabilityCatalog.byId.getValue("vip_auto_claim_experience")
        assertEquals("vip_auto_claim", expLeaf.parentId)
        assertEquals(setOf(SettingsCatalog.ID_VIP_AUTO_CLAIM_EXPERIENCE), expLeaf.settingIds)
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(expLeaf.id))
        val bcoinLeaf = DiagnosticCapabilityCatalog.byId.getValue("vip_auto_claim_bcoin")
        assertEquals("vip_auto_claim", bcoinLeaf.parentId)
        assertEquals(setOf(SettingsCatalog.ID_VIP_AUTO_CLAIM_BCOIN), bcoinLeaf.settingIds)
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(bcoinLeaf.id))
        val parent = requireNotNull(DiagnosticFeatureRegistry.descriptorOrNull("vip_auto_claim"))
        assertEquals(DiagnosticFeatureCategory.GENERAL, parent.category)
        assertTrue(parent.runtimeEvidenceExpected)
    }

    fun `feed auto refresh guard is an independent v52 capability and sponsorblock maps seekbar highlight`() {
        assertTrue(DiagnosticCapabilityCatalog.VERSION >= 52)
        val added = DiagnosticCapabilityCatalog.definitions.filter { it.introducedCatalogVersion == 52 }
        assertEquals(setOf("feed_auto_refresh_guard"), added.map { it.id }.toSet())
        val leaf = added.single()
        assertEquals("feed_auto_refresh_guard", leaf.parentId)
        assertEquals(setOf(SettingsCatalog.ID_FEED_PREVENT_AUTO_REFRESH), leaf.settingIds)
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(leaf.id))
        assertFalse(leaf.id in DiagnosticCapabilityCatalog.splitParents)
        val descriptor = requireNotNull(DiagnosticFeatureRegistry.descriptorOrNull("feed_auto_refresh_guard"))
        assertEquals(DiagnosticFeatureCategory.GENERAL, descriptor.category)
        assertTrue(descriptor.runtimeEvidenceExpected)

        assertTrue(SettingsCatalog.ID_SPONSORBLOCK_SEEKBAR_HIGHLIGHT in DiagnosticCapabilityCatalog.byId.getValue("sponsorblock").settingIds)
        assertTrue(SettingsCatalog.ID_SPONSORBLOCK_SEEKBAR_HIGHLIGHT in DiagnosticCapabilityCatalog.byId.getValue("sponsorblock_story").settingIds)
    }

    fun `host predictive back is an independent v44 compatibility capability`() {
        assertTrue(DiagnosticCapabilityCatalog.VERSION >= 44)
        val added = DiagnosticCapabilityCatalog.definitions.filter { it.introducedCatalogVersion == 44 }
        assertEquals(setOf("host_predictive_back"), added.map { it.id }.toSet())
        val leaf = added.single()
        assertEquals("host_predictive_back", leaf.parentId)
        assertEquals(setOf(SettingsCatalog.ID_HOST_PREDICTIVE_BACK), leaf.settingIds)
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(leaf.id))
        assertFalse(leaf.id in DiagnosticCapabilityCatalog.splitParents)
        val descriptor = requireNotNull(DiagnosticFeatureRegistry.descriptorOrNull("host_predictive_back"))
        assertEquals(DiagnosticFeatureCategory.COMPATIBILITY, descriptor.category)
        assertTrue(descriptor.runtimeEvidenceExpected)
    }

    fun `system environment leaves are independent v43 compatibility capabilities under system_environment_detection`() {
        assertTrue(DiagnosticCapabilityCatalog.VERSION >= 43)
        val added = DiagnosticCapabilityCatalog.definitions.filter { it.introducedCatalogVersion == 43 }
        assertEquals(setOf("system_environment_root", "system_environment_hook"), added.map { it.id }.toSet())
        assertTrue("system_environment_detection" in DiagnosticCapabilityCatalog.splitParents)
        assertFalse("system_environment_detection" in DiagnosticCapabilityCatalog.leafIds)
        assertEquals(2, added.map { it.labelRes }.distinct().size)
        added.forEach { leaf ->
            assertEquals("system_environment_detection", leaf.parentId)
            assertEquals(setOf("system.env_detection.blocked"), leaf.settingIds)
            assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(leaf.id))
        }
        val descriptor = requireNotNull(DiagnosticFeatureRegistry.descriptorOrNull("system_environment_detection"))
        assertEquals(DiagnosticFeatureCategory.COMPATIBILITY, descriptor.category)
        assertTrue(descriptor.runtimeEvidenceExpected)
    }

    fun `frame forced mode option has an independent catalog leaf covering both settings`() {
        val leaf = DiagnosticCapabilityCatalog.byId.getValue("player_frame_interpolation_mode")
        assertEquals("player_capabilities", leaf.parentId)
        assertEquals(
            setOf("player.frame_interpolation.force_mode", "player.frame_interpolation.mode"),
            leaf.settingIds
        )
        assertEquals(42, leaf.introducedCatalogVersion)
        assertEquals(
            DiagnosticCapabilityCatalog.runtimeSupport("player_frame_interpolation_thermal_control"),
            DiagnosticCapabilityCatalog.runtimeSupport(leaf.id)
        )
    }

    fun `frame temperature choice has an independent catalog leaf without invented runtime evidence`() {
        val leaf = DiagnosticCapabilityCatalog.byId.getValue("player_frame_interpolation_thermal_control")
        assertEquals(setOf("player.frame_interpolation.disable_thermal_control"), leaf.settingIds)
        assertEquals(32, leaf.introducedCatalogVersion)
        assertEquals(DiagnosticCapabilityCatalog.runtimeSupport("player_frame_interpolation_status_toast"),
            DiagnosticCapabilityCatalog.runtimeSupport(leaf.id))
    }

    fun playerSpeedMenuHasItsOwnRuntimeCapabilityUnderPlayerSpeed() {
        val capability = DiagnosticCapabilityCatalog.byId.getValue("player_speed_menu_percents")
        assertEquals("player_speed", capability.parentId)
        assertEquals(setOf("player.speed_menu.percents"), capability.settingIds)
        assertEquals(28, capability.introducedCatalogVersion)
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(capability.id))
        val descriptor = DiagnosticFeatureRegistry.descriptorOrNull(capability.id)!!
        assertEquals(DiagnosticFeatureCategory.PLAYER_AND_DETAIL, descriptor.category)
        assertTrue(descriptor.runtimeEvidenceExpected)
    }

    fun commentReplyButtonHasItsOwnRuntimeCapabilityAndSetting() {
        val capability = DiagnosticCapabilityCatalog.byId.getValue("comments_reply_button_removed")
        assertEquals("comment_reply_button", capability.parentId)
        assertEquals(setOf("comments.reply_button.removed"), capability.settingIds)
        assertEquals(24, capability.introducedCatalogVersion)
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(capability.id))
        val descriptor = DiagnosticFeatureRegistry.descriptorOrNull(capability.id)!!
        assertEquals(DiagnosticFeatureCategory.COMMENTS, descriptor.category)
        assertTrue(descriptor.runtimeEvidenceExpected)
        assertNotEquals("comment_purify", capability.parentId)
    }

    fun everySettingsEntryIsMappedOrExplicitlyLocalAndLeafIdsAreUnique() {
        val catalog = DiagnosticCapabilityCatalog
        assertEquals(catalog.definitions.size, catalog.leafIds.size)
        assertEquals(SettingsCatalog.specs.map { it.id }.toSet(),
            catalog.definitions.flatMap { it.settingIds }.toSet() + catalog.localOnlySettings.keys)
        assertTrue(catalog.leafIds.all { it.matches(Regex("^[a-z][a-z0-9_]{0,63}$")) })
        assertEquals(512, HostRuntimeDiagnosticsCodec.MAX_FEATURE_COUNT)
        assertEquals(128 * 1024, HostRuntimeDiagnosticsCodec.MAX_PAYLOAD_CHARS)
        assertTrue(DiagnosticFeatureRegistry.ids.size <= HostRuntimeDiagnosticsCodec.MAX_FEATURE_COUNT)
        assertTrue(catalog.splitParents.intersect(catalog.leafIds).isEmpty())
        catalog.definitions.forEach { definition ->
            assertEquals(definition.labelRes, DiagnosticFeatureRegistry.titleResId(definition.id))
        }
        catalog.splitParents.forEach { parentId ->
            assertNotNull("Missing titleResId for split parent $parentId", DiagnosticFeatureRegistry.titleResId(parentId))
        }
    }

    fun interactiveWhitelistChangesRequireExplicitDiagnosticMapping() {
        val expected = buildSet {
            VersionAdapter.PLAYER_INTERACTIVE_MOSS_FAMILIES.forEach { family ->
                assertNotEquals("unknown", family.diagnosticFamilyId)
                family.clearNames.forEach { add("${family.diagnosticFamilyId}/guide/$it") }
                family.dmClearNames.forEach { add("${family.diagnosticFamilyId}/dm/$it") }
            }
            add("command")
            add("activity")
        }
        assertEquals(expected, DiagnosticCapabilityCatalog.byLocatorKey.keys)
    }

    fun videoTitleFreeCopyIsAnIndependentV39CapabilityBesideCommentAndDescription() {
        assertTrue(DiagnosticCapabilityCatalog.VERSION >= 39)
        val added = DiagnosticCapabilityCatalog.definitions.filter { it.introducedCatalogVersion == 39 }
        assertEquals(setOf("free_copy_title_enabled"), added.map { it.id }.toSet())
        val capability = added.single()
        // 与评论、简介同属 free_copy 父项，各有各的安装回执和运行证据，所以是独立叶子。
        assertEquals("free_copy", capability.parentId)
        assertEquals("free_copy", DiagnosticCapabilityCatalog.byId.getValue("free_copy_comment_enabled").parentId)
        assertEquals("free_copy", DiagnosticCapabilityCatalog.byId.getValue("free_copy_description_enabled").parentId)
        assertEquals(setOf("free_copy.title.enabled"), capability.settingIds)
        assertEquals(SettingsCatalog.byId.getValue("free_copy.title.enabled").labelRes, capability.labelRes)
        // 口径与简介一致：宿主点命中后会上报运行证据（OBSERVED）。
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(capability.id))
        assertEquals(DiagnosticCapabilityCatalog.runtimeSupport("free_copy_description_enabled"),
            DiagnosticCapabilityCatalog.runtimeSupport(capability.id))
    }

    fun aiCommentFilterIsAnIndependentV38CapabilityUnderTheCommentFilter() {
        assertTrue(DiagnosticCapabilityCatalog.VERSION >= 38)
        val added = DiagnosticCapabilityCatalog.definitions.filter { it.introducedCatalogVersion == 38 }
        assertEquals(setOf("comments_fish_filter_enabled"), added.map { it.id }.toSet())
        val capability = added.single()
        // 与关键词、等级、发布者判据同属 comment_filter 安装组，共用同一批列表边界。
        assertEquals("comment_filter", capability.parentId)
        assertEquals(
            setOf("comments.fish_filter.enabled", "comments.fish_filter.sensitivity", "comments.fish_filter.nickname_words",
                "comments.fish_filter.text_words", "comments.fish_filter.whitelist", "comments.fish_filter.protect_high_level",
                "comments.fish_filter.strong_mode"),
            capability.settingIds
        )
        assertEquals(SettingsCatalog.byId.getValue("comments.fish_filter.enabled").labelRes, capability.labelRes)
        // 叶子能力的运行期口径与同组兄弟一致（由安装器自己上报覆盖单位，不另设支持等级）。
        assertEquals(DiagnosticCapabilityCatalog.runtimeSupport("comments_user_filter_enabled"),
            DiagnosticCapabilityCatalog.runtimeSupport(capability.id))
    }

    fun guestBrowsingAndIncognitoHaveIndependentV37Capabilities() {
        assertTrue(DiagnosticCapabilityCatalog.VERSION >= 37)
        val added = DiagnosticCapabilityCatalog.definitions.filter { it.introducedCatalogVersion == 37 }
        val expected = mapOf(
            "guest_browsing" to "browsing.no_login.enabled",
            "incognito_privacy" to "privacy.incognito.enabled"
        )
        assertEquals(expected.keys, added.map { it.id }.toSet())
        added.forEach { capability ->
            assertEquals(capability.id, capability.parentId)
            assertEquals(setOf(expected.getValue(capability.id)), capability.settingIds)
            assertEquals(SettingsCatalog.byId.getValue(expected.getValue(capability.id)).labelRes,
                capability.labelRes)
            assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(capability.id))
            assertFalse(capability.id in DiagnosticCapabilityCatalog.splitParents)
        }
    }

    fun codecPreferenceAndDecodeModeHaveIndependentCapabilityLeaves() {
        val codec = DiagnosticCapabilityCatalog.byId.getValue("player_codec_preference")
        val decode = DiagnosticCapabilityCatalog.byId.getValue("player_decode_mode")
        assertEquals("player_capabilities", codec.parentId)
        assertEquals("player_capabilities", decode.parentId)
        assertEquals(setOf("player.codec.preference"), codec.settingIds)
        assertEquals(setOf("player.decode.mode"), decode.settingIds)
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(codec.id))
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(decode.id))
    }

    fun bufferStrategyAndPreloadRemainSeparateRuntimeCapabilities() {
        val strategy = DiagnosticCapabilityCatalog.byId.getValue("player_buffer_strategy")
        val preload = DiagnosticCapabilityCatalog.byId.getValue("player_buffer_preload")
        assertEquals("player_buffer", strategy.parentId)
        assertEquals("player_buffer", preload.parentId)
        assertEquals(setOf("player.buffer.mode", "player.buffer.seconds", "player.buffer.memory_mb"), strategy.settingIds)
        assertEquals(setOf("player.buffer.mode", "player.buffer.disk_mb", "player.buffer.wifi_only"), preload.settingIds)
        assertEquals(22, strategy.introducedCatalogVersion)
        assertEquals(22, preload.introducedCatalogVersion)
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(strategy.id))
        assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(preload.id))
    }

    /**
     * VERSION 涨了就必须有条目标在这个新版本上。
     *
     * 客户端按"比我已知版本更新"做增量，所以 VERSION=N 而没有任何条目
     * `introducedCatalogVersion == N` 时，增量是空集——新增的能力永远同步不下去。
     * 2026-09-11 真出过这个错：VERSION 从 4 跳到 6，9 个新条目却全标成 5。
     */
    fun bumpingTheCatalogVersionRequiresAtLeastOneEntryIntroducedAtThatVersion() {
        val introduced = DiagnosticCapabilityCatalog.definitions.map { it.introducedCatalogVersion }
        assertEquals(DiagnosticCapabilityCatalog.VERSION, introduced.max())
        assertTrue(introduced.all { it in 1..DiagnosticCapabilityCatalog.VERSION })
    }

    @org.junit.Test
    fun serverCatalogIsAProjectionOfTheAndroidDirectoryNotASecondManualRegistry() {
        val file = File("../../server/src/analytics/capability-catalog.json")
        // 服务端目录仅保留在本地；公开仓库仍运行所有 Android 目录完整性测试。
        org.junit.Assume.assumeTrue("Local server projection is not available in this checkout", file.isFile)
        val root = JSONObject(file.readText())
        assertEquals(DiagnosticCapabilityCatalog.VERSION, root.getInt("version"))
        val rows = root.getJSONArray("capabilities")
        val ids = linkedSetOf<String>()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val id = row.getString("id")
            assertTrue(ids.add(id))
            val local = DiagnosticCapabilityCatalog.byId.getValue(id)
            assertEquals(local.parentId, row.getString("parent"))
            assertEquals(local.introducedCatalogVersion, row.optInt("since", 1))
            assertEquals(DiagnosticCapabilityCatalog.runtimeSupport(id), row.getInt("runtime"))
            assertTrue(row.getString("label").isNotBlank())
        }
        assertEquals(DiagnosticCapabilityCatalog.leafIds, ids)
    }

    fun allLeafCapabilitiesFitOneBoundedReportWithoutDroppingTheTail() {
        val failedId = "live_room_element_game_promotion"
        val features = DiagnosticCapabilityCatalog.definitions.map {
            if (it.id == failedId) DiagnosticHostFeature(it.id, DiagnosticEvidence.NOT_AVAILABLE,
                DiagnosticFeatureInstallState.FAILED, 0, "INSTALLER_EXCEPTION", true, runtimeError = true)
            else DiagnosticHostFeature(it.id, DiagnosticEvidence.APPLIED, DiagnosticFeatureInstallState.PARTIAL,
                256, "PARTIAL_COVERAGE", true, runtimeError = true)
        }
        val parents = DiagnosticCapabilityCatalog.splitParents.map {
            DiagnosticHostFeature(it, DiagnosticEvidence.APPLIED, DiagnosticFeatureInstallState.PARTIAL,
                256, "PARTIAL_COVERAGE", true, runtimeError = true)
        }
        val model = ModuleHealthEvaluator.evaluate(inputs(hostRuntimeReceiptAvailable = true).copy(
            hostFeatures = features + parents, frameworkVersion = "V".repeat(64), frameworkVersionCode = 2147483647L, hostInstallChainState = DiagnosticHostInstallChainState.COMPLETED
        ))
        val bytes = TelemetryPayloadCodec.encode(model,
            TelemetryIdentity("3e5f6a7b-8c9d-4e0f-9a1b-2c3d4e5f6a7b", "0123456789abcdefghijklmnopqrstuvwxyzABCDEFG"),
            TelemetryEncodingEnvironment("7f3c1e2a-9b44-4c8e-a1d2-0f5e6a7b8c9d","stable",100,"armeabi-v7a",100000,100000,
                device = com.Bilibili_Innocent_Lab.xposedmodule.telemetry.TelemetryDeviceProfile("厂".repeat(64),"型".repeat(64),"hyperos")))
        assertTrue(bytes.size <= TelemetryPayloadCodec.MAX_PAYLOAD_BYTES)
        val root = JSONObject(String(bytes, Charsets.UTF_8))
        assertEquals(features.size, root.getJSONArray("features").length())
        val leaf = root.getJSONArray("features").getJSONObject(0)
        assertEquals("partial", leaf.getString("state"))
        assertEquals(256, leaf.getInt("hook_count"))
        assertTrue(leaf.getBoolean("runtime_error"))
        val rows = root.getJSONArray("features")
        val failed = (0 until rows.length()).map(rows::getJSONObject).single { it.getString("id") == failedId }
        assertEquals("INSTALLER_EXCEPTION", failed.getString("reason_code"))
        assertTrue(root.getBoolean("snapshot_complete"))
        assertEquals(parents.size, root.getJSONArray("feature_groups").length())
        assertFalse(String(bytes, Charsets.UTF_8).contains("clearAttention"))
        val host = HostRuntimeDiagnosticsSnapshot(1, "tv.danmaku.bili",
            features.map { HostRuntimeFeatureEvidence(it.featureId,1,1,1,HostFeatureInstallState.PARTIAL,256,"PARTIAL_COVERAGE",true) })
        assertEquals(features.size, HostRuntimeDiagnosticsCodec.decodeOrNull(HostRuntimeDiagnosticsCodec.encode(host))?.features?.size)
    }

    fun unverifiedAndPartialStatesSurviveTheHostProtocolWithoutBecomingInstalled() {
        val partial = HostRuntimeFeatureEvidence("comments_search_links_removed",1,1,0,HostFeatureInstallState.PARTIAL,1,"PARTIAL_COVERAGE",true)
        val unknown = HostRuntimeFeatureEvidence("comments_vote_widgets_removed",0,0,0,HostFeatureInstallState.UNKNOWN,0,"CAPABILITY_UNVERIFIED")
        val snapshot = HostRuntimeDiagnosticsSnapshot(1,"tv.danmaku.bili",listOf(partial,unknown))
        val decoded = HostRuntimeDiagnosticsCodec.decodeOrNull(HostRuntimeDiagnosticsCodec.encode(snapshot))!!
        assertEquals(HostFeatureInstallState.PARTIAL,decoded.features[0].installState)
        assertEquals(HostFeatureInstallState.UNKNOWN,decoded.features[1].installState)
        assertTrue(decoded.features[0].runtimeError)
        assertEquals(0,decoded.installedFeatureCount)
        assertEquals(1,decoded.failedFeatureCount)
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (DiagnosticCapabilityCatalogTest) -> Unit) {
            val s = DiagnosticCapabilityCatalogTest()
            block(s)
        }
        val landscape = DiagnosticCapabilityCatalog.childrenOf("player_landscape_elements")
        assertEquals(16, landscape.size)
        landscape.forEach { assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(it.id)) }
        val toolbar = DiagnosticCapabilityCatalog.childrenOf("player_toolbar_elements")
        assertEquals(4, toolbar.size)
        toolbar.forEach { assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(it.id)) }
        runIsolated { s -> s.`v59 player auto hdr leaf covers all three settings without invented runtime evidence`() }
        runIsolated { s -> s.`v58 host perf capabilities are four independent self-parent leaves within server budget`() }
        runIsolated { s -> s.`v57 player super resolution leaf covers all three settings without invented runtime evidence`() }
        runIsolated { s -> s.`v56 live offline redirect and auto expand leaves are independent self-parent capabilities`() }
        runIsolated { s -> s.`v55 comment promo filter is an independent capability under comment_filter`() }
        runIsolated { s -> s.`v54 live pip player toolbar landscape extension and comment actions are independent capabilities`() }
        runIsolated { s -> s.`vip auto claim leaves are independent v53 general capabilities under vip_auto_claim`() }
        runIsolated { s -> s.`feed auto refresh guard is an independent v52 capability and sponsorblock maps seekbar highlight`() }
        runIsolated { s -> s.`host predictive back is an independent v44 compatibility capability`() }
        runIsolated { s -> s.`system environment leaves are independent v43 compatibility capabilities under system_environment_detection`() }
        runIsolated { s -> s.`frame forced mode option has an independent catalog leaf covering both settings`() }
        runIsolated { s -> s.`frame temperature choice has an independent catalog leaf without invented runtime evidence`() }
        runIsolated { s -> s.playerSpeedMenuHasItsOwnRuntimeCapabilityUnderPlayerSpeed() }
        runIsolated { s -> s.commentReplyButtonHasItsOwnRuntimeCapabilityAndSetting() }
        runIsolated { s -> s.everySettingsEntryIsMappedOrExplicitlyLocalAndLeafIdsAreUnique() }
        runIsolated { s -> s.interactiveWhitelistChangesRequireExplicitDiagnosticMapping() }
        runIsolated { s -> s.videoTitleFreeCopyIsAnIndependentV39CapabilityBesideCommentAndDescription() }
        runIsolated { s -> s.aiCommentFilterIsAnIndependentV38CapabilityUnderTheCommentFilter() }
        runIsolated { s -> s.guestBrowsingAndIncognitoHaveIndependentV37Capabilities() }
        runIsolated { s -> s.codecPreferenceAndDecodeModeHaveIndependentCapabilityLeaves() }
        runIsolated { s -> s.bufferStrategyAndPreloadRemainSeparateRuntimeCapabilities() }
        runIsolated { s -> s.bumpingTheCatalogVersionRequiresAtLeastOneEntryIntroducedAtThatVersion() }
        runIsolated { s -> s.allLeafCapabilitiesFitOneBoundedReportWithoutDroppingTheTail() }
        runIsolated { s -> s.unverifiedAndPartialStatesSurviveTheHostProtocolWithoutBecomingInstalled() }
    }
}

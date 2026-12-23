// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #54 wiring and discipline contracts:
 * - No hardcoded obfuscated KMP class letters (`api.d` / `api.f`) or single-version branches;
 * - Report default-unblock never intercepts or strips `add_blacklist` from submit requests;
 * - Dislike no-auto-fold clears `is_folded_reply` only when `action == 2`;
 * - Both toggles stay wired end-to-end across prefs, catalogs, diagnostics, highlights, and UI.
 */
class CommentActionsIssue54ContractTest {

    @Test
    fun `dislike auto fold stays obfuscation-free and preserves dislike highlight`() {
        val adapter = SourceContract.read("hook/adapter/CommentDislikeAdapter.kt")
        val installer = SourceContract.read("hook/feature/CommentDislikeFoldFeatureInstaller.kt")
        val wire = SourceContract.read("hook/adapter/wire/CommentDislikeFoldWireFilter.kt")

        assertFalse(adapter.contains("common.api.d"))
        assertFalse(adapter.contains("common.api.f"))
        assertFalse(installer.contains("common.api.d"))
        assertFalse(installer.contains("common.api.f"))
        assertTrue(adapter.contains("https://api.bilibili.com/x/v2/reply/hate"))
        assertTrue(installer.contains("CommentDislikeAdapter.ACTION_DISLIKED"))
        assertTrue(wire.contains("CommentDislikeAdapter.ACTION_DISLIKED"))
        assertTrue(installer.contains("KmpGrpcWireChannel.installRawBytes"))
        assertTrue(installer.contains("KotlinMossChannel.install"))
        assertTrue(installer.contains("DislikeResponse"))
        assertTrue(installer.contains("getIsFoldedReply"))
        assertTrue(installer.after("getIsFolded.name").before("javaReloadInstalled = true").contains("KotlinMossChannel.isRaw()"))
    }

    @Test
    fun `report default unblock never strips add_blacklist and guards delete comment`() {
        val policy = SourceContract.read("hook/feature/comment/CommentReportUnblockPolicy.kt")
        val installer = SourceContract.read("hook/feature/CommentReportUnblockFeatureInstaller.kt")

        assertFalse(policy.contains("\"add_blacklist\""))
        assertFalse(installer.contains("\"add_blacklist\""))
        assertFalse(installer.contains("reply/report"))
        assertTrue(policy.contains("ev.isTrusted!==true"))
        assertTrue(policy.contains("删除|刪除|delete"))
        assertTrue(installer.contains("CommentReportUnblockPolicy.isCommentReportUrl"))
        assertTrue(installer.contains("MAX_CLIENT_CLASSES"))
    }

    @Test
    fun `issue54 toggles are registered end to end`() {
        val prefs = SourceContract.read("hook/feature/FeaturePreferences.kt")
        val entry = SourceContract.read("hook/HookEntry.kt")
        val catalog = SourceContract.read("settings/backup/SettingsCatalog.kt")
        val specs = SourceContract.read("settings/backup/specs/CommentCatalogSpecs.kt")
        val diagReg = SourceContract.read("diagnostics/DiagnosticFeatureRegistry.kt")
        val diagCat = SourceContract.read("diagnostics/DiagnosticCapabilityCatalog.kt")
        val uiCat = SourceContract.read("ui/activity/SettingsUiCatalog.kt")
        val sections = SourceContract.read("ui/activity/EnhanceSettingsSections.kt")
        val presenter = SourceContract.read("ui/activity/SettingCommandsPresenter.kt")
        val main = SourceContract.read("ui/activity/MainActivity.kt")
        val highlights = SourceContract.read("ui/release/ReleaseHighlightsCatalog.kt")

        for (pref in listOf("DISABLE_COMMENT_DISLIKE_AUTO_FOLD", "DISABLE_COMMENT_REPORT_DEFAULT_BLACKLIST")) {
            assertTrue("Missing pref $pref", prefs.contains(pref))
            assertTrue("Missing uiCat $pref", uiCat.contains(pref))
            assertTrue("Missing sections $pref", sections.contains(pref))
            assertTrue("Missing presenter $pref", presenter.contains(pref))
            assertTrue("Missing main $pref", main.contains(pref))
        }
        assertTrue(entry.contains("CommentDislikeFoldFeatureInstaller("))
        assertTrue(entry.contains("CommentReportUnblockFeatureInstaller("))
        assertTrue(entry.after("StartupAdapterPlan.ProcessRole.WEB").contains("CommentReportUnblockFeatureInstaller("))
        assertTrue(catalog.contains("ID_COMMENT_DISLIKE_AUTO_FOLD_DISABLED"))
        assertTrue(catalog.contains("ID_COMMENT_REPORT_DEFAULT_UNBLOCK"))
        assertTrue(specs.contains("ID_COMMENT_DISLIKE_AUTO_FOLD_DISABLED"))
        assertTrue(specs.contains("ID_COMMENT_REPORT_DEFAULT_UNBLOCK"))
        assertTrue(diagReg.contains("\"comment_dislike_fold\""))
        assertTrue(diagReg.contains("\"comment_report_unblock\""))
        assertTrue(diagCat.contains("\"comments_dislike_auto_fold_disabled\""))
        assertTrue(diagCat.contains("\"comments_report_default_unblock_enabled\""))
        assertTrue(highlights.contains("ID_COMMENT_DISLIKE_AUTO_FOLD_DISABLED"))
        assertTrue(highlights.contains("ID_COMMENT_REPORT_DEFAULT_UNBLOCK"))
    }
}

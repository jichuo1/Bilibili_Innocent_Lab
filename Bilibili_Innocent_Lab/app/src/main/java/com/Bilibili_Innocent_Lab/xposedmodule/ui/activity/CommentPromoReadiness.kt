// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierModelCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentPageContextTracker
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.InstalledCommentModelRecord
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OfficialCommentModelSpec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiState

internal enum class CommentPromoReadinessStatus {
    READY,
    READY_RESTART_REQUIRED,
    RULES_ONLY_UNSUPPORTED,
    MODEL_UNSUPPORTED,
    MODEL_MISSING,
    PLUGIN_UNAVAILABLE
}

internal data class CommentPromoReadiness(
    val status: CommentPromoReadinessStatus,
    val selectedModelName: String?,
    val pluginState: MediaPluginUiState,
    val pluginSnapshot: MediaPluginStatusSnapshot? = null,
    val hasInstalledPromoModel: Boolean = false
) {
    val isEffective: Boolean
        get() = status == CommentPromoReadinessStatus.READY ||
            status == CommentPromoReadinessStatus.READY_RESTART_REQUIRED

    val pluginUsable: Boolean
        get() = pluginState == MediaPluginUiState.READY ||
            pluginState == MediaPluginUiState.INSTALLED_RESTART_REQUIRED

    val canPickInstalledCac: Boolean
        get() = hasInstalledPromoModel && pluginUsable
}

/**
 * 纯 Kotlin 推广评论屏蔽就绪度评估器：统一依据当前所选模型、已下载模型清单与官方分类器插件状态
 * 判定「屏蔽推广评论」是否生效，并产出精确的提示与引导分支。
 */
internal object CommentPromoReadinessEvaluator {

    fun evaluate(
        selectedEngineModeId: String,
        records: Map<String, InstalledCommentModelRecord>,
        catalog: List<OfficialCommentModelSpec>,
        pluginSnapshot: MediaPluginStatusSnapshot?
    ): CommentPromoReadiness {
        val mode = OjinjinEngineMode.fromId(selectedEngineModeId)
        val pluginState = pluginSnapshot?.state ?: MediaPluginUiState.NOT_INSTALLED
        val hasInstalledPromo = records.values.any(CommentPageContextTracker::supportsPromoForRecord)
        if (mode == OjinjinEngineMode.RULES_ONLY) {
            return CommentPromoReadiness(
                status = CommentPromoReadinessStatus.RULES_ONLY_UNSUPPORTED,
                selectedModelName = null,
                pluginState = pluginState,
                pluginSnapshot = pluginSnapshot,
                hasInstalledPromoModel = hasInstalledPromo
            )
        }

        val selection = CommentClassifierModelCatalog.resolveSelectionToInstalled(mode, records, catalog)
        val catalogName = catalog.firstOrNull {
            it.id.equals(mode.id, ignoreCase = true) ||
                it.legacyId?.equals(mode.id, ignoreCase = true) == true
        }?.let { spec ->
            spec.profile?.title?.takeIf(String::isNotBlank) ?: spec.title
        }
        val selectedName = when {
            selection.isReady -> selection.modelMappings.values.singleOrNull()?.let(records::get)?.displayName
                ?: catalogName
                ?: if (mode == OjinjinEngineMode.CASCADE) null else mode.id
            else -> catalogName ?: mode.id
        }

        if (!CommentPageContextTracker.supportsPromoDetection(mode)) {
            return CommentPromoReadiness(
                status = CommentPromoReadinessStatus.MODEL_UNSUPPORTED,
                selectedModelName = selectedName,
                pluginState = pluginState,
                pluginSnapshot = pluginSnapshot,
                hasInstalledPromoModel = hasInstalledPromo
            )
        }

        if (!selection.isReady) {
            return CommentPromoReadiness(
                status = CommentPromoReadinessStatus.MODEL_MISSING,
                selectedModelName = selectedName,
                pluginState = pluginState,
                pluginSnapshot = pluginSnapshot,
                hasInstalledPromoModel = hasInstalledPromo
            )
        }

        val resolvedRecords = selection.modelMappings.values.mapNotNull(records::get)
        if (resolvedRecords.isEmpty() || resolvedRecords.none(CommentPageContextTracker::supportsPromoForRecord)) {
            return CommentPromoReadiness(
                status = CommentPromoReadinessStatus.MODEL_UNSUPPORTED,
                selectedModelName = selectedName,
                pluginState = pluginState,
                pluginSnapshot = pluginSnapshot,
                hasInstalledPromoModel = hasInstalledPromo
            )
        }

        val status = when (pluginState) {
            MediaPluginUiState.READY -> CommentPromoReadinessStatus.READY
            MediaPluginUiState.INSTALLED_RESTART_REQUIRED -> CommentPromoReadinessStatus.READY_RESTART_REQUIRED
            else -> CommentPromoReadinessStatus.PLUGIN_UNAVAILABLE
        }
        return CommentPromoReadiness(
            status = status,
            selectedModelName = selectedName,
            pluginState = pluginState,
            pluginSnapshot = pluginSnapshot,
            hasInstalledPromoModel = hasInstalledPromo
        )
    }
}

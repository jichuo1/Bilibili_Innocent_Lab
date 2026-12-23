// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinFusionWeights
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinNeuralScore
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierModelCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierPluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierProviderState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierRuntimeCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelRepo
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelRoleHint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentPageContextTracker
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.InstalledCommentModelRecord
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OfficialCommentModelFamily
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OfficialCommentModelSpec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiState
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.spi.PluginCommentBatchScore
import com.bilab.plugin.api.spi.PluginCommentPageItem
import java.io.File
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentPromoReadinessTest {

    private val cacV320Id = "meguvizcac_v3_2_0_aegisprism_zenith_crown_bootable_v12"
    private val cacV03Id = "cac_v03_2x4_e192"
    private val ojProId = "ojinjinnet_v1_4_0_pro"

    private fun record(
        id: String,
        displayName: String = id,
        formatHint: String
    ) = InstalledCommentModelRecord(
        id = id,
        sizeBytes = 1024L,
        sha256 = "0".repeat(64),
        displayName = displayName,
        formatHint = formatHint,
        versionTag = "v3.2.0",
        installedAtMs = 1L
    )

    private fun plugin(state: MediaPluginUiState) = MediaPluginStatusSnapshot(
        pluginId = OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID,
        state = state,
        versionName = "1.1.0",
        quarantineReason = if (state == MediaPluginUiState.QUARANTINED) PluginQuarantineReason.BOOT_CRASH_LOOP else null,
        runtimeAbi = "arm64-v8a"
    )

    private val sampleCatalog = listOf(
        OfficialCommentModelSpec(
            id = cacV320Id,
            repo = CommentModelRepo.MEGUVIZ_CAC,
            versionTag = "v3.2.0",
            family = OfficialCommentModelFamily.MEGUVIZ_CAC_V25,
            roleHint = CommentModelRoleHint.CAC,
            title = "MeguvizCAC v3.2.0",
            subtitle = "MeguvizCAC",
            fileName = "cac-v3.2.0.zip",
            sizeBytes = 28_000_000L,
            sha256 = "a".repeat(64),
            downloadUrl = "https://example.invalid/cac.zip",
            isLatestInRepo = true
        ),
        OfficialCommentModelSpec(
            id = ojProId,
            repo = CommentModelRepo.OJINJIN_NET,
            versionTag = "v1.4.0",
            family = OfficialCommentModelFamily.OJINJIN_NET,
            roleHint = CommentModelRoleHint.OJINJIN_PRO,
            title = "OjinjinNet Pro v1.4.0",
            subtitle = "OjinjinNet Pro",
            fileName = "oj-pro.zip",
            sizeBytes = 12_000_000L,
            sha256 = "b".repeat(64),
            downloadUrl = "https://example.invalid/oj.zip",
            isLatestInRepo = true
        )
    )

    @Test
    fun `readiness evaluator distinguishes every model and plugin prerequisite state`() {
        val cacRecord = record(cacV320Id, "MeguvizCAC v3.2.0", "cac_v25")
        val cacV03Record = record(cacV03Id, "MeguvizCAC v0.3", "cac_v03")
        val ojProRecord = record(ojProId, "OjinjinNet Pro v1.4.0", "ojinjin")

        // 1. Rules only without installed CAC model -> cannot pick installed CAC yet.
        val rulesNoModel = CommentPromoReadinessEvaluator.evaluate(
            selectedEngineModeId = OjinjinEngineMode.RULES_ONLY.id,
            records = emptyMap(),
            catalog = sampleCatalog,
            pluginSnapshot = plugin(MediaPluginUiState.READY)
        )
        assertEquals(CommentPromoReadinessStatus.RULES_ONLY_UNSUPPORTED, rulesNoModel.status)
        assertFalse(rulesNoModel.isEffective)
        assertFalse(rulesNoModel.canPickInstalledCac)

        // 2. Rules only WITH installed CAC model + usable plugin -> guides straight to model chooser.
        val rulesWithCac = CommentPromoReadinessEvaluator.evaluate(
            selectedEngineModeId = OjinjinEngineMode.RULES_ONLY.id,
            records = mapOf(cacRecord.id to cacRecord),
            catalog = sampleCatalog,
            pluginSnapshot = plugin(MediaPluginUiState.READY)
        )
        assertEquals(CommentPromoReadinessStatus.RULES_ONLY_UNSUPPORTED, rulesWithCac.status)
        assertTrue(rulesWithCac.canPickInstalledCac)

        // 3. Non-CAC or legacy CAC v0.3 selected -> MODEL_UNSUPPORTED.
        val ojSelected = CommentPromoReadinessEvaluator.evaluate(
            selectedEngineModeId = ojProId,
            records = mapOf(ojProRecord.id to ojProRecord, cacRecord.id to cacRecord),
            catalog = sampleCatalog,
            pluginSnapshot = plugin(MediaPluginUiState.READY)
        )
        assertEquals(CommentPromoReadinessStatus.MODEL_UNSUPPORTED, ojSelected.status)
        assertEquals("OjinjinNet Pro v1.4.0", ojSelected.selectedModelName)
        assertTrue(ojSelected.canPickInstalledCac)

        val oldCacSelected = CommentPromoReadinessEvaluator.evaluate(
            selectedEngineModeId = cacV03Id,
            records = mapOf(cacV03Record.id to cacV03Record),
            catalog = sampleCatalog,
            pluginSnapshot = plugin(MediaPluginUiState.READY)
        )
        assertEquals(CommentPromoReadinessStatus.MODEL_UNSUPPORTED, oldCacSelected.status)
        assertFalse(oldCacSelected.canPickInstalledCac)

        // 4. Custom local ZIP with non-CAC formatHint -> MODEL_UNSUPPORTED; with cac_v25 -> READY.
        val nonCacCustom = record(CommentClassifierModelCatalog.CUSTOM_LOCAL_MODEL_ID, "local-v03.zip", "cac_v03")
        val customOld = CommentPromoReadinessEvaluator.evaluate(
            selectedEngineModeId = OjinjinEngineMode.CUSTOM_LOCAL.id,
            records = mapOf(nonCacCustom.id to nonCacCustom),
            catalog = sampleCatalog,
            pluginSnapshot = plugin(MediaPluginUiState.READY)
        )
        assertEquals(CommentPromoReadinessStatus.MODEL_UNSUPPORTED, customOld.status)
        assertFalse(customOld.isEffective)

        val cacCustom = record(CommentClassifierModelCatalog.CUSTOM_LOCAL_MODEL_ID, "local-v320.zip", "cac_v25")
        val customReady = CommentPromoReadinessEvaluator.evaluate(
            selectedEngineModeId = OjinjinEngineMode.CUSTOM_LOCAL.id,
            records = mapOf(cacCustom.id to cacCustom),
            catalog = sampleCatalog,
            pluginSnapshot = plugin(MediaPluginUiState.READY)
        )
        assertEquals(CommentPromoReadinessStatus.READY, customReady.status)
        assertTrue(customReady.isEffective)

        // 5. CAC v3.2.0 selected in prefs but missing on disk -> MODEL_MISSING.
        val missingModel = CommentPromoReadinessEvaluator.evaluate(
            selectedEngineModeId = cacV320Id,
            records = emptyMap(),
            catalog = sampleCatalog,
            pluginSnapshot = plugin(MediaPluginUiState.READY)
        )
        assertEquals(CommentPromoReadinessStatus.MODEL_MISSING, missingModel.status)
        assertEquals("MeguvizCAC v3.2.0", missingModel.selectedModelName)
        assertFalse(missingModel.isEffective)

        // 6. CAC v3.2.0 installed, plugin unavailable (NOT_INSTALLED / DISABLED / QUARANTINED / ABI_UNSUPPORTED).
        for (badState in listOf(
            MediaPluginUiState.NOT_INSTALLED,
            MediaPluginUiState.DISABLED,
            MediaPluginUiState.QUARANTINED,
            MediaPluginUiState.ABI_UNSUPPORTED
        )) {
            val res = CommentPromoReadinessEvaluator.evaluate(
                selectedEngineModeId = cacV320Id,
                records = mapOf(cacRecord.id to cacRecord),
                catalog = sampleCatalog,
                pluginSnapshot = plugin(badState)
            )
            assertEquals("Expected PLUGIN_UNAVAILABLE for $badState", CommentPromoReadinessStatus.PLUGIN_UNAVAILABLE, res.status)
            assertFalse(res.isEffective)
            assertFalse(res.canPickInstalledCac)
        }

        // 7. CAC v3.2.0 installed + plugin INSTALLED_RESTART_REQUIRED / READY -> effective.
        val restartReq = CommentPromoReadinessEvaluator.evaluate(
            selectedEngineModeId = cacV320Id,
            records = mapOf(cacRecord.id to cacRecord),
            catalog = sampleCatalog,
            pluginSnapshot = plugin(MediaPluginUiState.INSTALLED_RESTART_REQUIRED)
        )
        assertEquals(CommentPromoReadinessStatus.READY_RESTART_REQUIRED, restartReq.status)
        assertTrue(restartReq.isEffective)

        val ready = CommentPromoReadinessEvaluator.evaluate(
            selectedEngineModeId = cacV320Id,
            records = mapOf(cacRecord.id to cacRecord),
            catalog = sampleCatalog,
            pluginSnapshot = plugin(MediaPluginUiState.READY)
        )
        assertEquals(CommentPromoReadinessStatus.READY, ready.status)
        assertTrue(ready.isEffective)
        assertEquals("MeguvizCAC v3.2.0", ready.selectedModelName)

        // Family helper checks stay aligned between specs and records.
        assertTrue(CommentPageContextTracker.supportsPromoForSpec(sampleCatalog[0]))
        assertFalse(CommentPageContextTracker.supportsPromoForSpec(sampleCatalog[1]))
    }

    @Test
    fun `runtime coordinator propagates promoProbs, skips page fusion when usePageContext is false, and degrades on legacy or mismatched promoProbs`() {
        var batchCalls = 0
        var pageCalls = 0
        var responseMode = "normal"

        val provider = object : CommentClassifierPluginProvider {
            override val state: CommentClassifierProviderState = CommentClassifierProviderState.READY
            override fun isReadyFor(mode: OjinjinEngineMode): Boolean = true
            override fun prepareForMode(
                mode: OjinjinEngineMode,
                hostCodeCache: File,
                runtimeAbi: String?,
                log: (String, String) -> Unit
            ): CommentClassifierProviderState = CommentClassifierProviderState.READY

            override fun predictBatch(texts: List<String>, mode: OjinjinEngineMode): PluginCommentBatchScore {
                batchCalls++
                return when (responseMode) {
                    "legacy_null" -> PluginCommentBatchScore(
                        logits = FloatArray(texts.size) { 0f },
                        usedTiers = Array(texts.size) { mode.id },
                        escalatedCount = 0,
                        calibratedProbs = FloatArray(texts.size) { 0.05f }
                    )
                    "size_mismatch" -> PluginCommentBatchScore(
                        logits = FloatArray(texts.size) { 0f },
                        usedTiers = Array(texts.size) { mode.id },
                        escalatedCount = 0,
                        calibratedProbs = FloatArray(texts.size) { 0.05f },
                        promoProbs = FloatArray(texts.size + 2) { 0.99f }
                    )
                    else -> PluginCommentBatchScore(
                        logits = FloatArray(texts.size) { -2.0f },
                        usedTiers = Array(texts.size) { mode.id },
                        escalatedCount = 0,
                        calibratedProbs = FloatArray(texts.size) { 0.01f },
                        promoProbs = FloatArray(texts.size) { idx ->
                            when {
                                texts[idx].contains("券后") -> 0.995f
                                texts[idx].contains("NaN") -> Float.NaN
                                else -> 0.03f
                            }
                        }
                    )
                }
            }

            override fun predictPageBatch(items: List<PluginCommentPageItem>, mode: OjinjinEngineMode): PluginCommentBatchScore {
                pageCalls++
                return predictBatch(items.map { it.text }, mode)
            }

            override fun fusionWeights(tier: String): OjinjinFusionWeights? = null
            override fun releaseIfIdle(): Boolean = true
        }

        val directExecutor = object : AbstractExecutorService() {
            override fun shutdown() = Unit
            override fun shutdownNow(): List<Runnable> = emptyList()
            override fun isShutdown(): Boolean = false
            override fun isTerminated(): Boolean = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
            override fun execute(command: Runnable) = command.run()
        }

        val coordinator = CommentClassifierRuntimeCoordinator(
            providerLookup = { provider },
            abiResolver = { "arm64-v8a" },
            backgroundExecutor = directExecutor
        )
        val cacMode = OjinjinEngineMode(cacV320Id)

        // Promo-only path passes usePageContext=false -> invokes lean predictBatch, not predictPageBatch.
        coordinator.prewarmPageBatch(
            items = listOf(
                PluginCommentPageItem(text = "券后29.9置顶蓝链", postedEpochSec = 1795674000L, isTop = true, videoId = "1:77"),
                PluginCommentPageItem(text = "正常NaN测试", postedEpochSec = 1795674010L, isTop = false, videoId = "1:77"),
                PluginCommentPageItem(text = "普通观众评论", postedEpochSec = 1795674020L, isTop = false, videoId = "1:77")
            ),
            mode = cacMode,
            hostCodeCache = File("build"),
            usePageContext = false
        )
        assertEquals(1, batchCalls)
        assertEquals(0, pageCalls)
        assertEquals(
            OjinjinNeuralScore(-2.0f, cacV320Id, 0.01f, 0.995f),
            coordinator.lookupCached("券后29.9置顶蓝链", cacMode, "1:77")?.score
        )
        assertNull(coordinator.lookupCached("正常NaN测试", cacMode, "1:77")?.score?.promoProb)
        assertEquals(0.03f, coordinator.lookupCached("普通观众评论", cacMode, "1:77")?.score?.promoProb)

        // Legacy 4-arg plugin score (promoProbs == null) succeeds cleanly with promoProb == null.
        responseMode = "legacy_null"
        coordinator.prewarmPageBatch(
            items = listOf(PluginCommentPageItem(text = "旧插件测试评论")),
            mode = cacMode,
            hostCodeCache = File("build"),
            usePageContext = false
        )
        assertNull(coordinator.lookupCached("旧插件测试评论", cacMode)?.score?.promoProb)

        // Mismatched promoProbs array size degrades safely without discarding AI probabilities.
        responseMode = "size_mismatch"
        coordinator.prewarmPageBatch(
            items = listOf(PluginCommentPageItem(text = "长度异常测试评论")),
            mode = cacMode,
            hostCodeCache = File("build"),
            usePageContext = false
        )
        val mismatchCached = coordinator.lookupCached("长度异常测试评论", cacMode)?.score
        assertEquals(0.05f, mismatchCached?.calibratedProb)
        assertNull(mismatchCached?.promoProb)
    }
}

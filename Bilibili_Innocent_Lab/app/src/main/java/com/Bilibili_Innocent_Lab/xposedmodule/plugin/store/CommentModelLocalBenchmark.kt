// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.store

import android.content.Context
import android.os.Build
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.BilpCommentClassifierPluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierModelCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierProviderState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSignerRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostRuntimeDiagnosticsQueryContract
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.bilab.plugin.api.spi.PluginCommentClassifier
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * 在用户手机本机执行一次贴近真实评论长度分布的 20 条短评推理基准，
 * 并将当前设备的真实 `条/秒` 与单条平均延迟（ms）持久化到模型仓库目录。
 */
internal object CommentModelLocalBenchmark {

    /** 12 条短评 + 5 条中评 + 3 条长评，对齐整页 20 条真实社区评论长度分布。 */
    val BENCHMARK_SAMPLE_COMMENTS: List<String> = listOf(
        "哈哈哈太真实了",
        "支持UP主，讲解很清楚",
        "确实难绷，看完了笑出声",
        "这段配乐真好听",
        "收藏了，晚上慢慢看",
        "请问封面是什么番",
        "原来还能这样理解",
        "这也太强了吧",
        "前面高能预警",
        "打卡支持一下",
        "下次一定投币",
        "这个细节没注意到",
        "不得不说这个角度很有意思，之前一直没往这方面想过",
        "看了两遍终于搞懂前面的伏笔，剪辑节奏也比上期稳了很多",
        "评论区大家别吵了，先把视频里展示的数据和原出处核对一下吧",
        "这个功能我用了一周，续航和发热控制确实比上一代改善明显",
        "从入门到进阶讲得由浅入深，小白也能跟着一步步配通整个流程",
        "平心而论，这类产品在实际日常使用中最大的瓶颈往往不是参数高低，而是不同场景切换时的稳定性表现。",
        "其实问题关键并不在单一功能强弱，而在于把高频日常操作精简到最低成本，让普通用户不用研究复杂设置就能长期稳定使用。",
        "看完完整评测最大的感受是，脱离具体真实负载只谈纸面指标意义有限，只有放进完整端到端流程里对比耗时与稳定性，才算得上真正可靠的参考。"
    )

    private val WARMUP_COMMENTS: List<String> = BENCHMARK_SAMPLE_COMMENTS.take(2)

    sealed class LocalBenchmarkOutcome {
        data class Success(val result: CommentModelDeviceBenchmark) : LocalBenchmarkOutcome()
        data object ModelNotInstalled : LocalBenchmarkOutcome()
        data object RuntimePluginRequired : LocalBenchmarkOutcome()
        data class Failed(val reason: String) : LocalBenchmarkOutcome()
    }

    fun runWithClassifier(
        modelId: String,
        sha256: String,
        modeId: String,
        classifier: PluginCommentClassifier,
        nanoClock: () -> Long = System::nanoTime
    ): CommentModelDeviceBenchmark {
        require(sha256.isNotBlank()) { "sha256 required" }
        // 先跑 2 条预热，避免首次 JIT / 线程池冷启干扰结果。
        classifier.predictBatch(WARMUP_COMMENTS, modeId)
        val startNs = nanoClock()
        val output = classifier.predictBatch(BENCHMARK_SAMPLE_COMMENTS, modeId)
        val elapsedNs = (nanoClock() - startNs).coerceAtLeast(1_000L)
        check(output.logits.size == BENCHMARK_SAMPLE_COMMENTS.size) {
            "unexpected output size ${output.logits.size}"
        }
        val pageLatencyMs = elapsedNs / 1_000_000.0
        val count = BENCHMARK_SAMPLE_COMMENTS.size
        val avgLatencyMs = pageLatencyMs / count
        val throughputPerSec = (count * 1_000.0) / pageLatencyMs
        return CommentModelDeviceBenchmark(
            modelId = modelId,
            sha256 = sha256,
            throughputPerSec = throughputPerSec,
            avgLatencyMs = avgLatencyMs,
            pageLatencyMs = pageLatencyMs,
            sampleCount = count
        )
    }

    fun runOnDevice(
        context: Context,
        store: CommentClassifierModelStore,
        modelId: String,
        runtimeAbi: String? = ModuleNativeLoader.runtimeAbi()
    ): LocalBenchmarkOutcome {
        val records = store.listInstalledRecords().associateBy { it.id }
        val installedId = CommentClassifierModelCatalog.findInstalledIdForSelection(modelId, records)
            ?: return LocalBenchmarkOutcome.ModelNotInstalled
        val record = records[installedId] ?: return LocalBenchmarkOutcome.ModelNotInstalled
        if (store.installedModelFile(installedId) == null) {
            return LocalBenchmarkOutcome.ModelNotInstalled
        }

        val appContext = context.applicationContext ?: context
        val repo = PluginRepository.fromContext(appContext)
        val entry = runCatching {
            repo.exportIndexDocument().entries.firstOrNull { it.pluginId == OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID }
        }.getOrNull()
        val packageFile = if (entry != null && entry.enabled) {
            runCatching { repo.installedPackageFile(OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID) }.getOrNull()
                ?.takeIf { it.isFile }
        } else {
            null
        }
        if (packageFile == null) {
            return LocalBenchmarkOutcome.RuntimePluginRequired
        }

        val hostVersionCode = resolveTargetHostVersionCode(appContext)
        val bundle = runCatching {
            BilpPackageVerifier.verify(
                packageFile = packageFile,
                hostVersionCode = hostVersionCode,
                signerRegistry = TrustedSignerRegistry()
            )
        }.getOrElse { err ->
            return LocalBenchmarkOutcome.Failed(err.message ?: "plugin_verify_failed")
        }

        val localSource = object : CommentModelSource {
            override fun fetchModelIndexJson(): String = store.exportIndexJson()
            override fun openModelZip(modelId: String): InputStream? =
                store.installedModelFile(modelId)?.let { FileInputStream(it) }
        }
        val provider = BilpCommentClassifierPluginProvider(
            bundle = bundle,
            packageFile = packageFile,
            pluginCacheRoot = File(appContext.noBackupFilesDir, "bil_plugins/local_bench_cache"),
            enabled = true,
            enforcePinnedOrtSpec = false,
            modelSourceLookup = { localSource }
        )

        return try {
            val mode = OjinjinEngineMode.fromId(installedId)
            val state = provider.prepareForMode(mode, appContext.codeCacheDir, runtimeAbi)
            if (state != CommentClassifierProviderState.READY) {
                return LocalBenchmarkOutcome.Failed("prepare_${state.name.lowercase()}")
            }
            // 先预热 2 条再计测 20 条真实样本。
            provider.predictBatch(WARMUP_COMMENTS, mode)
            val startNs = System.nanoTime()
            val out = provider.predictBatch(BENCHMARK_SAMPLE_COMMENTS, mode)
            val elapsedNs = (System.nanoTime() - startNs).coerceAtLeast(1_000L)
            if (out == null || out.logits.size != BENCHMARK_SAMPLE_COMMENTS.size) {
                val detail = provider.lastPredictFailureCause()?.takeIf { it.isNotBlank() }
                return LocalBenchmarkOutcome.Failed(if (detail != null) "predict_failed:$detail" else "predict_failed")
            }
            val pageLatencyMs = elapsedNs / 1_000_000.0
            val count = BENCHMARK_SAMPLE_COMMENTS.size
            val result = CommentModelDeviceBenchmark(
                modelId = installedId,
                sha256 = record.sha256,
                throughputPerSec = (count * 1_000.0) / pageLatencyMs,
                avgLatencyMs = pageLatencyMs / count,
                pageLatencyMs = pageLatencyMs,
                sampleCount = count
            )
            store.saveDeviceBenchmark(result)
            LocalBenchmarkOutcome.Success(result)
        } catch (t: Throwable) {
            LocalBenchmarkOutcome.Failed(t.message ?: t.javaClass.simpleName)
        } finally {
            provider.releaseIfIdle()
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveTargetHostVersionCode(context: Context): Long = runCatching {
        val info = context.packageManager.getPackageInfo(HostRuntimeDiagnosticsQueryContract.TARGET_PACKAGE, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
    }.getOrElse { 9_000_000L }
}

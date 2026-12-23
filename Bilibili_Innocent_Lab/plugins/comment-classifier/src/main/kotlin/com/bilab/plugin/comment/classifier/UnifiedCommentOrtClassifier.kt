// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.comment.classifier

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import com.bilab.plugin.api.spi.PluginCommentBatchScore
import com.bilab.plugin.api.spi.PluginCommentClassifier
import com.bilab.plugin.api.spi.PluginCommentPageItem
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets

internal enum class CommentModelFormat {
    OJINJIN,
    CAC_V25_MGVZ12,
    CAC_V03_LOOP,
    CAC_V02
}

/**
 * Unified ONNX comment classifier supporting:
 * - OjinjinNet series (`cascade`, `nano`, `lite`, `pro`, or any versioned `ojinjinnet_*` ID)
 * - MeguvizCAC series (any `cac_*` or `meguvizcac_*` ID in MGVZ12 v2.5, v0.3-Loop, or v0.2 layout)
 * - Custom local `.zip` import (`custom_local`) in any of the supported layouts.
 */
internal class UnifiedCommentOrtClassifier(
    private val modelDirs: Map<String, File>,
    intraOpThreads: Int = 2
) : PluginCommentClassifier {

    private val threads = intraOpThreads.coerceIn(1, 4)
    private val lock = Any()
    // The provider replaces the classifier when its materialized model directories change.
    private val modelFormats = HashMap<String, CommentModelFormat>()
    private val cacBackends = HashMap<String, AutoCloseable>(4)
    @Volatile
    private var ojinjinBackendOrNull: OjinjinOrtBackend? = null
    @Volatile
    private var closed = false

    override fun availableModes(): Set<String> = buildSet {
        if ("ojinjin_nano" in modelDirs) add("nano")
        if ("ojinjin_lite" in modelDirs) add("lite")
        if ("ojinjin_pro" in modelDirs) add("pro")
        if ("ojinjin_nano" in modelDirs && "ojinjin_pro" in modelDirs) add("cascade")
        addAll(modelDirs.keys)
    }

    override fun fusionWeightsJson(tier: String): String? {
        val normalizedKey = resolveModelKey(tier) ?: return null
        val dir = modelDirs[normalizedKey] ?: return null
        val file = File(dir, "fusion_weights.json")
        return if (file.isFile) runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull() else null
    }

    override fun predictBatch(texts: List<String>, mode: String): PluginCommentBatchScore {
        if (texts.isEmpty()) {
            return PluginCommentBatchScore(FloatArray(0), emptyArray(), 0, null)
        }
        check(!closed) { "UnifiedCommentOrtClassifier closed" }
        if (mode == "cascade") {
            return ensureOjinjinBackend(cascade = true).predictCascade(texts)
        }
        val key = resolveModelKey(mode) ?: error("Unsupported classifier mode '$mode'")
        val dir = modelDirs.getValue(key)
        val format = synchronized(lock) { modelFormats.getOrPut(key) { detectFormat(dir) } }
        return when (format) {
            CommentModelFormat.OJINJIN -> ensureOjinjinBackend().predictSingleKey(texts, key, mode)
            CommentModelFormat.CAC_V25_MGVZ12,
            CommentModelFormat.CAC_V03_LOOP,
            CommentModelFormat.CAC_V02 -> predictCac(texts, key, format)
        }
    }

    override fun predictPageBatch(items: List<PluginCommentPageItem>, mode: String): PluginCommentBatchScore {
        if (items.isEmpty()) {
            return PluginCommentBatchScore(FloatArray(0), emptyArray(), 0, null)
        }
        check(!closed) { "UnifiedCommentOrtClassifier closed" }
        if (mode == "cascade") {
            return ensureOjinjinBackend(cascade = true).predictCascade(items.map { it.text })
        }
        val key = resolveModelKey(mode) ?: error("Unsupported classifier mode '$mode'")
        val dir = modelDirs.getValue(key)
        val format = synchronized(lock) { modelFormats.getOrPut(key) { detectFormat(dir) } }
        return when (format) {
            CommentModelFormat.CAC_V25_MGVZ12 -> {
                val backend = getOrOpenCacBackend(key, format) as CacV25Mgvz12OrtBackend
                backend.predictPageBatch(items)
            }
            CommentModelFormat.OJINJIN -> ensureOjinjinBackend().predictSingleKey(items.map { it.text }, key, mode)
            CommentModelFormat.CAC_V03_LOOP, CommentModelFormat.CAC_V02 -> predictCac(items.map { it.text }, key, format)
        }
    }

    private fun ensureOjinjinBackend(cascade: Boolean = false): OjinjinOrtBackend {
        ojinjinBackendOrNull?.let { return it }
        synchronized(lock) {
            check(!closed) { "UnifiedCommentOrtClassifier closed" }
            ojinjinBackendOrNull?.let { return it }
            val shared = if (cascade && threads == CASCADE_THREADS &&
                "ojinjin_nano" in modelDirs && "ojinjin_pro" in modelDirs
            ) sharedCascadeEnvironment else null
            return OjinjinOrtBackend(
                shared ?: OrtEnvironment.getEnvironment(), modelDirs, threads, shareCascadeWorkers = shared != null
            ).also {
                ojinjinBackendOrNull = it
            }
        }
    }

    private fun resolveModelKey(mode: String): String? {
        if (mode in modelDirs) return mode
        if (mode == "nano" || mode == "lite" || mode == "pro") {
            val legacyKey = "ojinjin_$mode"
            if (legacyKey in modelDirs) return legacyKey
        }
        return null
    }

    private fun predictCac(texts: List<String>, modelKey: String, format: CommentModelFormat): PluginCommentBatchScore {
        val backend = getOrOpenCacBackend(modelKey, format)
        return when (backend) {
            is CacV25Mgvz12OrtBackend -> backend.predictBatch(texts)
            is CacV03LoopOrtBackend -> backend.predictBatch(texts)
            is CacV02OrtBackend -> backend.predictBatch(texts)
            else -> error("Unexpected backend for '$modelKey'")
        }
    }

    private fun getOrOpenCacBackend(modelKey: String, format: CommentModelFormat): AutoCloseable {
        synchronized(lock) {
            check(!closed) { "UnifiedCommentOrtClassifier closed" }
            cacBackends[modelKey]?.let { return it }
            val dir = requireNotNull(modelDirs[modelKey]) { "Missing model directory for '$modelKey'" }
            val created: AutoCloseable = when (format) {
                CommentModelFormat.CAC_V25_MGVZ12 -> CacV25Mgvz12OrtBackend.open(OrtEnvironment.getEnvironment(), dir, modelKey, threads)
                CommentModelFormat.CAC_V03_LOOP -> CacV03LoopOrtBackend(OrtEnvironment.getEnvironment(), dir, modelKey, threads)
                CommentModelFormat.CAC_V02 -> CacV02OrtBackend(OrtEnvironment.getEnvironment(), dir, modelKey, threads)
                CommentModelFormat.OJINJIN -> error("Expected CAC model in $dir but found OjinjinNet")
            }
            cacBackends[modelKey] = created
            return created
        }
    }

    override fun close() {
        val toClose: List<AutoCloseable>
        val ojBackend: OjinjinOrtBackend?
        synchronized(lock) {
            if (closed) return
            closed = true
            ojBackend = ojinjinBackendOrNull
            ojinjinBackendOrNull = null
            toClose = cacBackends.values.toList()
            cacBackends.clear()
        }
        runCatching { ojBackend?.close() }
        for (backend in toClose) {
            runCatching { backend.close() }
        }
    }

    companion object {
        private const val CASCADE_THREADS = 4

        // ORT owns one environment for the lifetime of the plugin classloader. If another
        // mode initialized it first, its sessions must continue using their own pools.
        private val sharedCascadeEnvironment: OrtEnvironment? by lazy {
            OrtEnvironment.ThreadingOptions().use { options ->
                options.setGlobalIntraOpNumThreads(CASCADE_THREADS)
                options.setGlobalInterOpNumThreads(1)
                options.setGlobalSpinControl(false)
                try {
                    OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_WARNING, "comment-classifier", options)
                } catch (_: IllegalStateException) {
                    null
                }
            }
        }

        fun detectFormat(dir: File): CommentModelFormat {
            if (OnnxSkeletonHydrator.resolveBundleFilesOrNull(dir) != null) {
                return CommentModelFormat.CAC_V25_MGVZ12
            }
            val manifestFile = File(dir, "manifest.json")
            if (manifestFile.isFile) {
                val obj = JSONObject(manifestFile.readText(StandardCharsets.UTF_8))
                if (obj.has("prelude_file") || obj.has("core_file")) {
                    return CommentModelFormat.CAC_V03_LOOP
                }
                if (obj.has("onnx_file")) {
                    return CommentModelFormat.CAC_V02
                }
            }
            if (File(dir, "prelude.onnx").isFile && File(dir, "core_step.onnx").isFile) {
                return CommentModelFormat.CAC_V03_LOOP
            }
            if (File(dir, "model_int8.onnx").isFile) {
                return CommentModelFormat.OJINJIN
            }
            val singleOnnx = dir.listFiles()?.firstOrNull { it.isFile && it.extension.equals("onnx", ignoreCase = true) }
            if (singleOnnx != null) {
                return CommentModelFormat.CAC_V02
            }
            error("Unable to detect ONNX model layout under $dir")
        }
    }
}

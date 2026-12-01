package com.bilab.plugin.api.spi

import java.io.File

/**
 * Batched comment neural prediction returned by a signed comment classifier plugin.
 *
 * When [calibratedProbs] is non-null, its entries represent temperature-calibrated probabilities
 * (e.g. MeguvizCAC) that can be mapped directly to `0..100` scores without auxiliary feature fusion.
 */
data class PluginCommentBatchScore(
    val logits: FloatArray,
    val usedTiers: Array<String>,
    val escalatedCount: Int = 0,
    val calibratedProbs: FloatArray? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PluginCommentBatchScore) return false
        return escalatedCount == other.escalatedCount &&
            logits.contentEquals(other.logits) &&
            usedTiers.contentEquals(other.usedTiers) &&
            calibratedProbs.contentEqualsOrNull(other.calibratedProbs)
    }

    override fun hashCode(): Int {
        var result = logits.contentHashCode()
        result = 31 * result + usedTiers.contentHashCode()
        result = 31 * result + escalatedCount
        result = 31 * result + (calibratedProbs?.contentHashCode() ?: 0)
        return result
    }
}

private fun FloatArray?.contentEqualsOrNull(other: FloatArray?): Boolean = when {
    this === other -> true
    this == null || other == null -> false
    else -> this.contentEquals(other)
}

/**
 * Pure-JVM neural comment classifier contract exposed by signed comment classifier plugins
 * (supporting OjinjinNet, MeguvizCAC, and local ONNX bundles).
 */
interface PluginCommentClassifier : AutoCloseable {
    fun predictBatch(texts: List<String>, mode: String): PluginCommentBatchScore

    fun availableModes(): Set<String>

    fun fusionWeightsJson(tier: String): String? = null

    override fun close() = Unit
}

/**
 * Reflection/SPI entry factory implemented by signed comment-ojinjin runtime plugins.
 */
interface PluginCommentClassifierFactory {
    fun open(
        nativeDir: File,
        modelDirs: Map<String, File>,
        intraOpThreads: Int = 2
    ): PluginCommentClassifier
}

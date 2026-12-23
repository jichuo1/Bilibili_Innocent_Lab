// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.api.spi

import java.io.File

/**
 * Zero-PII contextual item for page-level comment classification (e.g. MeguvizCAC Meta-V2.3).
 *
 * Strictly excludes user-identifying metadata (UID, username, IP, account level, like count).
 */
data class PluginCommentPageItem(
    val text: String,
    val postedEpochSec: Long? = null,
    val isTop: Boolean? = null,
    val replyCount: Int? = null,
    val videoTitle: String? = null,
    val videoId: String? = null,
    val crossVideoExactDupCount: Int = 1
)

/**
 * Batched comment neural prediction returned by a signed comment classifier plugin.
 *
 * When [calibratedProbs] is non-null, its entries represent temperature-calibrated probabilities
 * (e.g. MeguvizCAC) that can be mapped directly to `0..100` scores without auxiliary feature fusion.
 * When [promoProbs] is non-null, its entries represent calibrated commercial/promo probabilities.
 *
 * Binary-compatible with API level 2 plugins compiled against the original 4-parameter constructor.
 */
class PluginCommentBatchScore(
    val logits: FloatArray,
    val usedTiers: Array<String>,
    val escalatedCount: Int = 0,
    val calibratedProbs: FloatArray? = null
) {
    var promoProbs: FloatArray? = null
        private set

    constructor(
        logits: FloatArray,
        usedTiers: Array<String>,
        escalatedCount: Int,
        calibratedProbs: FloatArray?,
        promoProbs: FloatArray?
    ) : this(logits, usedTiers, escalatedCount, calibratedProbs) {
        this.promoProbs = promoProbs
    }

    operator fun component1(): FloatArray = logits
    operator fun component2(): Array<String> = usedTiers
    operator fun component3(): Int = escalatedCount
    operator fun component4(): FloatArray? = calibratedProbs
    operator fun component5(): FloatArray? = promoProbs

    fun copy(
        logits: FloatArray = this.logits,
        usedTiers: Array<String> = this.usedTiers,
        escalatedCount: Int = this.escalatedCount,
        calibratedProbs: FloatArray? = this.calibratedProbs
    ): PluginCommentBatchScore =
        PluginCommentBatchScore(logits, usedTiers, escalatedCount, calibratedProbs, this.promoProbs)

    fun copyWithPromo(
        logits: FloatArray = this.logits,
        usedTiers: Array<String> = this.usedTiers,
        escalatedCount: Int = this.escalatedCount,
        calibratedProbs: FloatArray? = this.calibratedProbs,
        promoProbs: FloatArray? = this.promoProbs
    ): PluginCommentBatchScore =
        PluginCommentBatchScore(logits, usedTiers, escalatedCount, calibratedProbs, promoProbs)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PluginCommentBatchScore) return false
        return escalatedCount == other.escalatedCount &&
            logits.contentEquals(other.logits) &&
            usedTiers.contentEquals(other.usedTiers) &&
            calibratedProbs.contentEqualsOrNull(other.calibratedProbs) &&
            promoProbs.contentEqualsOrNull(other.promoProbs)
    }

    override fun hashCode(): Int {
        var result = logits.contentHashCode()
        result = 31 * result + usedTiers.contentHashCode()
        result = 31 * result + escalatedCount
        result = 31 * result + (calibratedProbs?.contentHashCode() ?: 0)
        result = 31 * result + (promoProbs?.contentHashCode() ?: 0)
        return result
    }

    override fun toString(): String =
        "PluginCommentBatchScore(logits=${logits.contentToString()}, usedTiers=${usedTiers.contentToString()}, " +
            "escalatedCount=$escalatedCount, calibratedProbs=${calibratedProbs?.contentToString()}, " +
            "promoProbs=${promoProbs?.contentToString()})"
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

    /**
     * Optional Zero-PII page-context prediction (e.g. MeguvizCAC Meta-V2.3 cohort fusion).
     * Defaults to text-only [predictBatch] for legacy plugins or models without a page fusion head.
     */
    fun predictPageBatch(items: List<PluginCommentPageItem>, mode: String): PluginCommentBatchScore =
        predictBatch(items.map { it.text }, mode)

    fun availableModes(): Set<String>

    fun fusionWeightsJson(tier: String): String? = null

    override fun close() = Unit
}

/**
 * Reflection/SPI entry factory implemented by signed comment classifier runtime plugins.
 */
interface PluginCommentClassifierFactory {
    fun open(
        nativeDir: File,
        modelDirs: Map<String, File>,
        intraOpThreads: Int = 2
    ): PluginCommentClassifier
}

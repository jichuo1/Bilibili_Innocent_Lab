// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.ln

/**
 * Runtime inference engine / model selection for comment AI filtering
 * (OjinjinNet series, MeguvizCAC series, dynamically discovered releases,
 * local custom `.zip`, or built-in OjinjinRules).
 */
internal data class OjinjinEngineMode(val id: String) {

    fun requiredModelIds(): List<String> = when (id) {
        CASCADE.id -> listOf("ojinjin_nano", "ojinjin_pro")
        NANO.id -> listOf("ojinjin_nano")
        LITE.id -> listOf("ojinjin_lite")
        PRO.id -> listOf("ojinjin_pro")
        RULES_ONLY.id -> emptyList()
        else -> listOf(id)
    }

    companion object {
        val CASCADE = OjinjinEngineMode("cascade")
        val NANO = OjinjinEngineMode("nano")
        val LITE = OjinjinEngineMode("lite")
        val PRO = OjinjinEngineMode("pro")
        val CAC_V03_2X4_E192 = OjinjinEngineMode("cac_v03_2x4_e192")
        val CAC_V03_2X4_E128 = OjinjinEngineMode("cac_v03_2x4_e128")
        val CAC_V03_1X5_E128 = OjinjinEngineMode("cac_v03_1x5_e128")
        val CAC_V02 = OjinjinEngineMode("cac_v02")
        val CUSTOM_LOCAL = OjinjinEngineMode("custom_local")
        val RULES_ONLY = OjinjinEngineMode("rules")

        val DEFAULT = RULES_ONLY

        val BUILTIN_MODES: List<OjinjinEngineMode> = listOf(
            CASCADE,
            NANO,
            LITE,
            PRO,
            CAC_V03_2X4_E192,
            CAC_V03_2X4_E128,
            CAC_V03_1X5_E128,
            CAC_V02,
            CUSTOM_LOCAL,
            RULES_ONLY
        )

        private val SAFE_DYNAMIC_ID = Regex("^[a-z0-9][a-z0-9._-]{0,95}$")

        fun fromId(raw: String?): OjinjinEngineMode {
            val trimmed = raw?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
            if (trimmed.isEmpty()) return DEFAULT
            BUILTIN_MODES.firstOrNull { it.id == trimmed }?.let { return it }
            return if (SAFE_DYNAMIC_ID.matches(trimmed)) OjinjinEngineMode(trimmed) else DEFAULT
        }
    }
}

/**
 * Pure-text neural output emitted by the official comment classifier `.bilp v2` plugin.
 */
internal data class OjinjinNeuralScore(
    val logit: Float,
    val tier: String,
    val calibratedProb: Float? = null,
    val promoProb: Float? = null
)

/**
 * Fixed 10-feature fusion vector aligned 1:1 with `bil_edge.train.extract_fusion_features`.
 */
internal data class OjinjinFusionAuxFeatures(
    val namePts: Int,
    val textPts: Int,
    val levelPts: Int,
    val rootEchoPts: Int,
    val videoEchoPts: Int,
    val cleanLen: Int,
    val isSub: Boolean,
    val hasOwnerLink: Boolean,
    val isLv5Plus: Boolean
)

/**
 * Linear logistic fusion weights matching `fusion_weights.json` shipped with OjinjinNet v1.5.0.
 */
internal data class OjinjinFusionWeights(
    val weights: DoubleArray,
    val bias: Double
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is OjinjinFusionWeights && bias == other.bias && weights.contentEquals(other.weights))

    override fun hashCode(): Int = 31 * weights.contentHashCode() + bias.hashCode()
}

/**
 * Pure-Kotlin 10-dimensional linear logistic fusion scorer aligned 1:1 with
 * `E:\bil-edge-classifier\src\bil_edge\train.py`.
 */
internal object OjinjinFusionScorer {

    // Baked-in OjinjinNet v1.5.0 calibrated logistic fusion heads.
    private val DEFAULT_WEIGHTS_BY_TIER: Map<String, OjinjinFusionWeights> = mapOf(
        "nano" to OjinjinFusionWeights(
            weights = doubleArrayOf(
                0.9028208443642027,
                3.2108943788446207,
                0.3102612331015015,
                1.172181838169677,
                -0.155726729389237,
                0.577623772240242,
                1.133147442587823,
                0.01459286078863772,
                0.6088012224850785,
                -0.4534242582645527
            ),
            bias = -0.9535159060042339
        ),
        "lite" to OjinjinFusionWeights(
            weights = doubleArrayOf(
                0.820217,
                3.228677,
                0.406079,
                1.190759,
                0.087201,
                0.517015,
                1.026518,
                -0.044586,
                0.544042,
                -0.418666
            ),
            bias = -1.234041
        ),
        "pro" to OjinjinFusionWeights(
            weights = doubleArrayOf(
                0.854787,
                3.23917,
                0.373328,
                1.097062,
                -0.320251,
                0.494712,
                0.94725,
                0.023271,
                0.496745,
                -0.387051
            ),
            bias = -1.094524
        )
    )

    private val EXPECTED_FEATURE_NAMES = listOf(
        "neural_logit",
        "name_pts_norm",
        "text_pts_norm",
        "level_pts_norm",
        "root_echo_norm",
        "video_echo_norm",
        "log_clean_len",
        "is_sub",
        "has_owner_link",
        "is_lv5_plus"
    )

    fun defaultWeightsForTier(tier: String): OjinjinFusionWeights {
        DEFAULT_WEIGHTS_BY_TIER[tier]?.let { return it }
        val normalized = tier.trim().lowercase(java.util.Locale.ROOT)
        val mappedKey = when {
            normalized == "pro" || normalized.endsWith("_pro") || "-pro" in normalized -> "pro"
            normalized == "lite" || normalized.endsWith("_lite") || "-lite" in normalized -> "lite"
            else -> "nano"
        }
        return DEFAULT_WEIGHTS_BY_TIER.getValue(mappedKey)
    }

    fun parseFusionWeightsJson(rawJson: String): OjinjinFusionWeights? = runCatching {
        val obj = JSONObject(rawJson)
        val namesArr = obj.getJSONArray("feature_names")
        if (namesArr.length() != EXPECTED_FEATURE_NAMES.size) return@runCatching null
        for (i in EXPECTED_FEATURE_NAMES.indices) {
            if (namesArr.getString(i) != EXPECTED_FEATURE_NAMES[i]) return@runCatching null
        }
        val weightsArr = obj.getJSONArray("weights")
        if (weightsArr.length() != EXPECTED_FEATURE_NAMES.size) return@runCatching null
        val weights = DoubleArray(EXPECTED_FEATURE_NAMES.size) { weightsArr.getDouble(it) }
        val bias = obj.getDouble("bias")
        OjinjinFusionWeights(weights, bias)
    }.getOrNull()

    fun fuseProbability(
        neural: OjinjinNeuralScore,
        features: OjinjinFusionAuxFeatures,
        overrideWeights: OjinjinFusionWeights? = null
    ): Double {
        val fw = overrideWeights ?: defaultWeightsForTier(neural.tier)
        val x = doubleArrayOf(
            neural.logit.toDouble(),
            features.namePts / 55.0,
            features.textPts / 75.0,
            features.levelPts / 14.0,
            features.rootEchoPts / 24.0,
            features.videoEchoPts / 24.0,
            ln(1.0 + maxOf(0, features.cleanLen)) / 6.0,
            if (features.isSub) 1.0 else 0.0,
            if (features.hasOwnerLink) 1.0 else 0.0,
            if (features.isLv5Plus) 1.0 else 0.0
        )
        var z = fw.bias
        for (i in fw.weights.indices) {
            z += fw.weights[i] * x[i]
        }
        val clamped = z.coerceIn(-30.0, 30.0)
        return 1.0 / (1.0 + exp(-clamped))
    }

    internal fun cleanLength(normText: String): Int =
        FishScorePolicy.EMOTE_PLACEHOLDER.replace(normText, "").length
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Golden verification for 10-dimensional [OjinjinFusionScorer] and neural path inside [FishScorePolicy].
 */
class OjinjinFusionScorerTest {

    @Test
    fun `10-feature fusion probabilities match bil_edge python reference`() {
        // Case 1: 小蓝的大肥鱼 (Lv2, neural logit = +1.25)
        val normName1 = TextNormalizer.forMatching("小蓝的大肥鱼")
        val normMsg1 = TextNormalizer.forMatching("这个视频讲得挺清楚的")
        val aux1 = OjinjinFusionAuxFeatures(
            namePts = FishScorePolicy.nameScore(normName1),
            textPts = FishScorePolicy.textScore(normMsg1, normName1),
            levelPts = FishScorePolicy.levelScore(2),
            rootEchoPts = 0,
            videoEchoPts = 0,
            cleanLen = OjinjinFusionScorer.cleanLength(normMsg1),
            isSub = false,
            hasOwnerLink = false,
            isLv5Plus = false
        )
        assertEquals(55, aux1.namePts)
        assertEquals(-8, aux1.textPts)
        assertEquals(14, aux1.levelPts)
        assertEquals(10, aux1.cleanLen)
        assertEquals(0.9931583, OjinjinFusionScorer.fuseProbability(OjinjinNeuralScore(1.25f, "nano"), aux1), 1e-4)
        assertEquals(0.99051899, OjinjinFusionScorer.fuseProbability(OjinjinNeuralScore(1.25f, "pro"), aux1), 1e-4)

        // Case 2: 深海大鱼君 sub-reply echoing root (Lv2, neural logit = -0.35)
        val normName2 = TextNormalizer.forMatching("深海大鱼君")
        val normMsg2 = TextNormalizer.forMatching("一米宽的画布能画出四季变化真的太有意思了")
        val root2 = FishRootEcho.Root.of("一米宽的画布能画出四季变化，镜头里的细节太绝了", "画家本人")
        val video2 = FishRootEcho.Video("画布四季变化", null)
        val aux2 = OjinjinFusionAuxFeatures(
            namePts = FishScorePolicy.nameScore(normName2),
            textPts = FishScorePolicy.textScore(normMsg2, normName2),
            levelPts = FishScorePolicy.levelScore(2),
            rootEchoPts = FishRootEcho.points(root2, normMsg2),
            videoEchoPts = video2.points(normMsg2),
            cleanLen = OjinjinFusionScorer.cleanLength(normMsg2),
            isSub = true,
            hasOwnerLink = false,
            isLv5Plus = false
        )
        assertEquals(22, aux2.namePts)
        assertEquals(0, aux2.textPts)
        assertEquals(24, aux2.rootEchoPts)
        assertEquals(0, aux2.videoEchoPts)
        assertEquals(20, aux2.cleanLen)
        assertEquals(0.8349171, OjinjinFusionScorer.fuseProbability(OjinjinNeuralScore(-0.35f, "nano"), aux2), 1e-4)
        assertEquals(0.76543374, OjinjinFusionScorer.fuseProbability(OjinjinNeuralScore(-0.35f, "pro"), aux2), 1e-4)

        // Case 3: Lv5 veteran ordinary commenter
        val normMsg3 = TextNormalizer.forMatching("我觉得讲得挺好，不过有些细节还能再补充一点")
        val aux3 = OjinjinFusionAuxFeatures(
            namePts = 0,
            textPts = FishScorePolicy.textScore(normMsg3, TextNormalizer.forMatching("普通人")),
            levelPts = FishScorePolicy.levelScore(5),
            rootEchoPts = 0,
            videoEchoPts = 0,
            cleanLen = OjinjinFusionScorer.cleanLength(normMsg3),
            isSub = false,
            hasOwnerLink = false,
            isLv5Plus = true
        )
        assertEquals(0.47479247, OjinjinFusionScorer.fuseProbability(OjinjinNeuralScore(0.8f, "nano"), aux3), 1e-4)
        assertEquals(0.42317648, OjinjinFusionScorer.fuseProbability(OjinjinNeuralScore(0.8f, "pro"), aux3), 1e-4)
    }

    @Test
    fun `fish score policy integrates neural fusion while respecting whitelist and lv5 guard`() {
        val plan = requireNotNull(FishScorePolicy.Config(enabled = true, engineModeId = "cascade").plan())
        assertEquals(OjinjinEngineMode.CASCADE, plan.engineMode)
        val neuralAi = OjinjinNeuralScore(logit = 3.2f, tier = "pro")
        assertTrue(FishScorePolicy.shouldRemove(plan, "路人", 10L, 2, "一段看似普通的AI赞美", neural = neuralAi))
        assertFalse(FishScorePolicy.shouldRemove(plan, "路人", 10L, 5, "一段看似普通的AI赞美", neural = neuralAi))
        val allow = requireNotNull(FishScorePolicy.Config(enabled = true, rawWhitelist = "10").plan())
        assertFalse(FishScorePolicy.shouldRemove(allow, "路人", 10L, 2, "一段看似普通的AI赞美", neural = neuralAi))
    }

    @Test
    fun `calibrated probability models map directly while preserving topic debiasing and guards`() {
        val standardPlan = requireNotNull(FishScorePolicy.Config(enabled = true, engineModeId = "cac_v03_2x4_e192").plan())
        assertEquals(OjinjinEngineMode.CAC_V03_2X4_E192, standardPlan.engineMode)
        assertEquals(listOf("cac_v03_2x4_e192"), standardPlan.engineMode.requiredModelIds())

        val dynamicPlan = requireNotNull(FishScorePolicy.Config(enabled = true, engineModeId = "ojinjinnet_v1_4_0_pro").plan())
        assertEquals(OjinjinEngineMode("ojinjinnet_v1_4_0_pro"), dynamicPlan.engineMode)
        assertEquals(listOf("ojinjinnet_v1_4_0_pro"), dynamicPlan.engineMode.requiredModelIds())

        // Suspicious nickname alone must NOT inflate MeguvizCAC human calibrated score.
        val cacHumanOnFishNick = OjinjinNeuralScore(logit = -1.6f, tier = "cac_v03_2x4_e192", calibratedProb = 0.18f)
        assertEquals(18, FishScorePolicy.score(standardPlan, "小蓝的大肥鱼", 2, "这个工具确实不错", neural = cacHumanOnFishNick))
        assertFalse(FishScorePolicy.shouldRemove(standardPlan, "小蓝的大肥鱼", 10L, 2, "这个工具确实不错", neural = cacHumanOnFishNick))

        // Calibrated AI scores use the selected threshold without applying the saved rule multiplier.
        val cacBorderline = OjinjinNeuralScore(logit = 0.6f, tier = "cac_v03_2x4_e192", calibratedProb = 0.64f)
        assertEquals(64, FishScorePolicy.score(standardPlan, "路人", 2, "普通文本", neural = cacBorderline))
        assertTrue(FishScorePolicy.shouldRemove(standardPlan, "路人", 10L, 2, "普通文本", neural = cacBorderline))
        assertFalse(FishScorePolicy.shouldRemove(standardPlan, "路人", 10L, 5, "普通文本", neural = cacBorderline))

        val loosePlan = requireNotNull(FishScorePolicy.Config(enabled = true, sensitivityId = "loose", engineModeId = "cac_v02").plan())
        assertFalse(FishScorePolicy.shouldRemove(loosePlan, "路人", 10L, 2, "普通文本", neural = cacBorderline))

        val strongPlan = requireNotNull(FishScorePolicy.Config(enabled = true, sensitivityId = "loose", strongMode = true, engineModeId = "cac_v03_1x5_e128").plan())
        assertEquals(40, FishScorePolicy.score(strongPlan, "路人", 2, "普通文本", neural = OjinjinNeuralScore(0f, "cac_v03_1x5_e128", 0.40f)))
        val fallback = FishScorePolicy.score(loosePlan, "深海大鱼君", 2, "这真是太精彩了")
        assertTrue(fallback > 0)
        assertEquals(fallback * 2, FishScorePolicy.score(strongPlan, "深海大鱼君", 2, "这真是太精彩了"))
    }

    @Test
    fun `meguvizcac v2x 3-zone calibrated probability maps cleanly across strict standard and loose thresholds`() {
        val modelId = "meguvizcac_v2_5_0_apexprism_zenith_bootable_v12"
        val strictPlan = requireNotNull(FishScorePolicy.Config(enabled = true, sensitivityId = "strict", engineModeId = modelId).plan())
        val standardPlan = requireNotNull(FishScorePolicy.Config(enabled = true, sensitivityId = "standard", engineModeId = modelId).plan())
        val loosePlan = requireNotNull(FishScorePolicy.Config(enabled = true, sensitivityId = "loose", engineModeId = modelId).plan())

        for (tier in listOf(modelId, "$modelId:r0", "custom_local:cac_v25")) {
            // z=0 human (p ~ 0.4874 in 3-zone LUT) must stay below STRICT (45).
            val humanZero = OjinjinNeuralScore(logit = 0.0f, tier = tier, calibratedProb = 0.4874f)
            assertEquals(44, FishScorePolicy.score(strictPlan, "普通人", 2, "写得不错", neural = humanZero))
            assertFalse(FishScorePolicy.shouldRemove(strictPlan, "普通人", 10L, 2, "写得不错", neural = humanZero))

            // Low human probability maps near 0.
            val humanClear = OjinjinNeuralScore(logit = -4.2f, tier = tier, calibratedProb = 0.002f)
            assertEquals(0, FishScorePolicy.score(strictPlan, "普通人", 2, "好耶", neural = humanClear))
            assertFalse(FishScorePolicy.shouldRemove(strictPlan, "普通人", 10L, 2, "好耶", neural = humanClear))

            // Borderline (0.496 <= p < 0.500): blocked in STRICT, kept in STANDARD.
            val strictOnly = OjinjinNeuralScore(logit = 2.9f, tier = tier, calibratedProb = 0.498f)
            assertTrue(FishScorePolicy.shouldRemove(strictPlan, "路人", 10L, 2, "普通文本", neural = strictOnly))
            assertFalse(FishScorePolicy.shouldRemove(standardPlan, "路人", 10L, 2, "普通文本", neural = strictOnly))

            // At certified 3-zone operating point p=0.500 (z=z_thr): score=60 -> blocked in STANDARD, kept in LOOSE.
            val atThreshold = OjinjinNeuralScore(logit = 3.36f, tier = tier, calibratedProb = 0.500f)
            assertEquals(60, FishScorePolicy.score(standardPlan, "路人", 2, "普通文本", neural = atThreshold))
            assertTrue(FishScorePolicy.shouldRemove(standardPlan, "路人", 10L, 2, "普通文本", neural = atThreshold))
            assertFalse(FishScorePolicy.shouldRemove(loosePlan, "路人", 10L, 2, "普通文本", neural = atThreshold))

            // High-confidence AI (p=0.9999): score=99 -> blocked even in LOOSE, still respects Lv5 guard.
            val highConfAi = OjinjinNeuralScore(logit = 6.1f, tier = tier, calibratedProb = 0.999986f)
            assertEquals(99, FishScorePolicy.score(loosePlan, "路人", 2, "普通文本", neural = highConfAi))
            assertTrue(FishScorePolicy.shouldRemove(loosePlan, "路人", 10L, 2, "普通文本", neural = highConfAi))
            assertFalse(FishScorePolicy.shouldRemove(loosePlan, "路人", 10L, 5, "普通文本", neural = highConfAi))
        }
    }

    @Test
    fun `parses valid fusion_weights json and rejects malformed payloads`() {
        val json = """
            {
              "feature_names": [
                "neural_logit", "name_pts_norm", "text_pts_norm", "level_pts_norm",
                "root_echo_norm", "video_echo_norm", "log_clean_len", "is_sub",
                "has_owner_link", "is_lv5_plus"
              ],
              "weights": [0.9, 3.2, 0.3, 1.1, -0.1, 0.5, 1.1, 0.01, 0.6, -0.4],
              "bias": -1.0
            }
        """.trimIndent()
        val parsed = OjinjinFusionScorer.parseFusionWeightsJson(json)
        assertNotNull(parsed)
        assertEquals(-1.0, parsed!!.bias, 1e-9)
        assertEquals(0.9, parsed.weights[0], 1e-9)
        assertEquals(null, OjinjinFusionScorer.parseFusionWeightsJson("{\"weights\":[1]}"))
    }

    @Test
    fun `neural path keeps evidence lazy and skips echo probes for calibrated CAC scores`() {
        val plan = requireNotNull(FishScorePolicy.Config(enabled = true).plan())
        var videoCalls = 0
        var extraCalls = 0

        // Calibrated low-score CAC: base=18, max extra bonus=24 (18+24=42 < 60), so neither video nor extra runs.
        val scoreLow = FishScorePolicy.score(
            plan = plan,
            name = "路人",
            level = 2,
            message = "今天真开心",
            video = {
                videoCalls++
                FishRootEcho.Video("今天真开心", null)
            },
            extra = {
                extraCalls++
                FishScorePolicy.Evidence(peerPoints = 12, accountPoints = 12)
            },
            neural = OjinjinNeuralScore(logit = -1.5f, tier = "cac_v03_2x4_e192", calibratedProb = 0.18f)
        )
        assertEquals(18, scoreLow)
        assertEquals(0, videoCalls)
        assertEquals(0, extraCalls)

        // Calibrated borderline CAC: base=45, max extra bonus=24 (45+24=69 >= 60), so extra runs once and pushes over 60 while video stays skipped.
        val scoreBorderline = FishScorePolicy.score(
            plan = plan,
            name = "路人",
            level = 2,
            message = "今天真开心",
            video = {
                videoCalls++
                FishRootEcho.Video("今天真开心", null)
            },
            extra = {
                extraCalls++
                FishScorePolicy.Evidence(peerPoints = 12, accountPoints = 6)
            },
            neural = OjinjinNeuralScore(logit = 0.1f, tier = "cac_v03_2x4_e192", calibratedProb = 0.45f)
        )
        assertEquals(63, scoreBorderline)
        assertEquals(0, videoCalls)
        assertEquals(1, extraCalls)

        // Dynamic versioned tier falls back to the matching Pro weights when fusion_weights.json is absent.
        assertEquals(
            OjinjinFusionScorer.defaultWeightsForTier("pro"),
            OjinjinFusionScorer.defaultWeightsForTier("ojinjinnet_v1_4_0_pro")
        )
    }

    @Test
    fun `meguvizcac promo head scores calibrated promo probabilities, ignores lv5 guard, and enforces cac-only gating`() {
        val cacV320 = "meguvizcac_v3_2_0_aegisprism_zenith_crown_bootable_v12"
        val cacV250 = "meguvizcac_v2_5_0_apexprism_zenith_bootable_v12"

        // Only MeguvizCAC v2.5+ / v3.x / custom_local allow promo activation; rules and older/OjinjinNet modes stay inert.
        for (unsupported in listOf("rules", "cascade", "nano", "lite", "pro", "ojinjinnet_v1_4_0_pro", "cac_v02", "cac_v03_2x4_e192", "cac_v03_1x5_e128")) {
            val cfg = FishScorePolicy.Config(enabled = false, promoEnabled = true, engineModeId = unsupported)
            assertFalse("mode $unsupported must not activate promo", cfg.promoEffective)
            assertFalse("mode $unsupported must not become active in promo-only", cfg.active)
            assertEquals(null, cfg.plan())
        }
        for (supported in listOf(cacV250, cacV320, "custom_local")) {
            val cfg = FishScorePolicy.Config(enabled = false, promoEnabled = true, engineModeId = supported)
            assertTrue("mode $supported should activate promo", cfg.promoEffective)
            assertTrue(cfg.active)
            val plan = requireNotNull(cfg.plan())
            assertFalse(plan.aiEnabled)
            assertTrue(plan.promoEnabled)
        }

        // Threshold mapping aligned with lut_promo_full: strict=0.400(45), standard=0.500(60), loose=0.750(75).
        assertTrue(FishScorePolicy.promoScore(0.05f) < 45)
        assertTrue(FishScorePolicy.promoScore(0.162f) < 45)
        assertEquals(45, FishScorePolicy.promoScore(0.400f))
        assertEquals(60, FishScorePolicy.promoScore(0.500f))
        assertEquals(75, FishScorePolicy.promoScore(0.750f))
        assertEquals(99, FishScorePolicy.promoScore(0.99999f))
        assertEquals(0, FishScorePolicy.promoScore(Float.NaN))
        assertEquals(0, FishScorePolicy.promoScore(Float.POSITIVE_INFINITY))

        val strictPromoOnly = requireNotNull(FishScorePolicy.Config(enabled = false, promoEnabled = true, sensitivityId = "strict", engineModeId = cacV320).plan())
        val standardPromoOnly = requireNotNull(FishScorePolicy.Config(enabled = false, promoEnabled = true, sensitivityId = "standard", engineModeId = cacV320).plan())
        val loosePromoOnly = requireNotNull(FishScorePolicy.Config(enabled = false, promoEnabled = true, sensitivityId = "loose", engineModeId = cacV320).plan())

        // Golden hard commercial comment (prob_ai=0.00024, prob_promo=0.99999) from an Lv6 UP host:
        // must be blocked even with protectHighLevel=true, unless author is in whitelist.
        val hardPromo = OjinjinNeuralScore(logit = -4.0f, tier = cacV320, calibratedProb = 0.00024f, promoProb = 0.99999f)
        assertTrue(FishScorePolicy.shouldRemove(strictPromoOnly, "大UP主", 999L, 6, "亲测好用！券后只要29.9元", neural = hardPromo))
        assertTrue(FishScorePolicy.shouldRemove(standardPromoOnly, "大UP主", 999L, 6, "亲测好用！券后只要29.9元", neural = hardPromo))
        assertTrue(FishScorePolicy.shouldRemove(loosePromoOnly, "大UP主", 999L, 6, "亲测好用！券后只要29.9元", neural = hardPromo))

        val whitelistedPromo = requireNotNull(
            FishScorePolicy.Config(enabled = false, promoEnabled = true, rawWhitelist = "999", engineModeId = cacV320).plan()
        )
        assertFalse(FishScorePolicy.shouldRemove(whitelistedPromo, "大UP主", 999L, 6, "亲测好用！券后只要29.9元", neural = hardPromo))

        // Borderline promo (0.45): blocked in STRICT, kept in STANDARD/LOOSE.
        val borderlineStrict = OjinjinNeuralScore(logit = -2.0f, tier = cacV320, calibratedProb = 0.02f, promoProb = 0.45f)
        assertTrue(FishScorePolicy.shouldRemove(strictPromoOnly, "路人", 11L, 6, "这个牌子性价比挺高", neural = borderlineStrict))
        assertFalse(FishScorePolicy.shouldRemove(standardPromoOnly, "路人", 11L, 6, "这个牌子性价比挺高", neural = borderlineStrict))

        // Standard promo (0.60): blocked in STRICT/STANDARD, kept in LOOSE.
        val standardPromo = OjinjinNeuralScore(logit = -2.0f, tier = cacV320, calibratedProb = 0.02f, promoProb = 0.60f)
        assertTrue(FishScorePolicy.shouldRemove(standardPromoOnly, "路人", 12L, 5, "评论区置顶有同款链接", neural = standardPromo))
        assertFalse(FishScorePolicy.shouldRemove(loosePromoOnly, "路人", 12L, 5, "评论区置顶有同款链接", neural = standardPromo))

        // Promo-only mode must NEVER block pure AI comments or built-in rule triggers, and fails open when promoProb is null.
        val pureAi = OjinjinNeuralScore(logit = 6.2f, tier = cacV320, calibratedProb = 0.9999f, promoProb = 0.01f)
        assertFalse(FishScorePolicy.shouldRemove(strictPromoOnly, "小蓝的大肥鱼", 13L, 2, "本鲸来汇报，太精彩了", neural = pureAi))
        val legacyNoPromoHead = OjinjinNeuralScore(logit = 6.2f, tier = cacV320, calibratedProb = 0.9999f, promoProb = null)
        assertFalse(FishScorePolicy.shouldRemove(strictPromoOnly, "小蓝的大肥鱼", 13L, 2, "本鲸来汇报", neural = legacyNoPromoHead))

        // Dual mode (AI + Promo) blocks both Lv2 AI spam and Lv6 promo while preserving ordinary comments.
        val dualPlan = requireNotNull(FishScorePolicy.Config(enabled = true, promoEnabled = true, engineModeId = cacV320).plan())
        assertTrue(dualPlan.describe().startsWith("fish+promo>="))
        assertTrue(FishScorePolicy.shouldRemove(dualPlan, "路人", 14L, 2, "AI夸夸", neural = pureAi))
        assertFalse(FishScorePolicy.shouldRemove(dualPlan, "大UP主", 15L, 6, "AI夸夸", neural = pureAi))
        assertTrue(FishScorePolicy.shouldRemove(dualPlan, "大UP主", 15L, 6, "券后29.9置顶蓝链", neural = hardPromo))
        val normalHuman = OjinjinNeuralScore(logit = -3.0f, tier = cacV320, calibratedProb = 0.02f, promoProb = 0.05f)
        assertFalse(FishScorePolicy.shouldRemove(dualPlan, "路人", 16L, 2, "讲得真好", neural = normalHuman))
    }
}

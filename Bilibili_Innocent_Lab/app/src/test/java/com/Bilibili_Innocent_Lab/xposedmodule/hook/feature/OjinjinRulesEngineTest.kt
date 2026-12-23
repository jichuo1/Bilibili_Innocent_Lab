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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Golden numerical parity tests comparing Kotlin [OjinjinRulesEngine] against
 * JS `E:/OjinjinRules/dist/ojinjin-rules-pro.js` (`v2.1.0`).
 */
class OjinjinRulesEngineTest {

    private data class GoldenCase(
        val uname: String,
        val level: Int?,
        val message: String,
        val isSub: Boolean,
        val expectedTextProb: Double,
        val expectedReplyProb: Double
    )

    private val goldenCases = listOf(
        GoldenCase(
            uname = "肥鱼", level = null,
            message = "哈哈哈哈哈哈这段我刚才又看了好一会儿", isSub = false,
            expectedTextProb = 0.10432281325877354,
            expectedReplyProb = 0.6771336045281456
        ),
        GoldenCase(
            uname = "赛博", level = null,
            message = "这段内容值得一看我已经看完整个过程了", isSub = false,
            expectedTextProb = 0.14884230843863056,
            expectedReplyProb = 0.5546162097237
        ),
        GoldenCase(
            uname = "小蓝的大肥鱼", level = 2,
            message = "本鲸来汇报啦（摇了摇尾巴）", isSub = false,
            expectedTextProb = 0.9045495655142561,
            expectedReplyProb = 0.8549047951624282
        ),
        GoldenCase(
            uname = "肥鱼", level = 2,
            message = "哈哈哈哈", isSub = false,
            expectedTextProb = 0.024375719961277922,
            expectedReplyProb = 0.5812142507291995
        ),
        GoldenCase(
            uname = "测试用户", level = 3,
            message = "从01:23讲到05:40，逻辑很清晰，值得收藏。", isSub = true,
            expectedTextProb = 0.682769785488085,
            expectedReplyProb = 0.6620224512104937
        ),
        GoldenCase(
            uname = "Ｄｅｅｐ\u200BＳｅｅｋ助手", level = 2,
            message = "确实", isSub = false,
            expectedTextProb = 0.02459307124964297,
            expectedReplyProb = 0.5812142507291995
        ),
        GoldenCase(
            uname = "路人", level = 4,
            message = "DeepSeek写的不错，作为AI语言模型我觉得很有道理——「重点」", isSub = false,
            expectedTextProb = 0.6766502571647833,
            expectedReplyProb = 0.35541971435073516
        ),
        GoldenCase(
            uname = "小明", level = 1,
            message = "哈哈哈笑死我了，这也太草了吧？？？", isSub = false,
            expectedTextProb = 0.027243469083168992,
            expectedReplyProb = 0.08867512798997461
        ),
        GoldenCase(
            uname = "Anya_Café", level = 2,
            message = "Café résumé naïve 123!!! [doge] @主人", isSub = false,
            expectedTextProb = 0.024832886778617638,
            expectedReplyProb = 0.0680402617454264
        )
    )

    @Test
    fun `matches ojinjin-rules-pro js within 1e-4 across golden cases`() {
        for (c in goldenCases) {
            val actualText = OjinjinRulesEngine.scoreText(c.message)
            val actualReply = OjinjinRulesEngine.scoreReply(c.message, c.uname, c.level, c.isSub)
            assertEquals("scoreText mismatch for '${c.message}'", c.expectedTextProb, actualText, 1e-4)
            assertEquals("scoreReply mismatch for '${c.uname}/${c.message}'", c.expectedReplyProb, actualReply, 1e-4)
        }
    }

    @Test
    fun `concurrent evaluation remains deterministic and thread-safe`() {
        val threads = (0 until 4).map {
            Thread {
                repeat(20) {
                    for (c in goldenCases) {
                        assertEquals(c.expectedTextProb, OjinjinRulesEngine.scoreText(c.message), 1e-4)
                        assertEquals(
                            c.expectedReplyProb,
                            OjinjinRulesEngine.scoreReply(c.message, c.uname, c.level, c.isSub),
                            1e-4
                        )
                    }
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertTrue(OjinjinRulesEngine.ownerLink("阿离的大肥鱼", "阿离酱"))
        assertFalse(OjinjinRulesEngine.ownerLink("阿离的大肥鱼", "路人甲"))
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.comment.classifier

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class OjinjinWordPieceTokenizerTest {

    @Test
    fun `Chinese fast path preserves zero duplicate unknown and extended vocabulary ids`() {
        val file = Files.createTempFile("han-vocab", ".txt").toFile()
        try {
            file.writeText("一\n[UNK]\n[CLS]\n[SEP]\n好\n㐀\n𠀀\n好\na\n")
            val tok = OjinjinWordPieceTokenizer(file)
            assertArrayEquals(
                longArrayOf(2, 8, 0, 7, 1, 5, 6, 8, 3),
                tok.encode("A一好龿㐀𠀀A")
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun `wordpiece tokenizer matches python reference on real vocab when present`() {
        val vocabFile = File("E:/bil-edge-classifier/exports_v15/nano_v15_final/vocab.txt")
        if (!vocabFile.isFile) return

        val tok = OjinjinWordPieceTokenizer(vocabFile)
        val c1 = tok.encode("哈哈哈笑死我了，这操作也太抽象了吧")
        assertArrayEquals(
            longArrayOf(101, 699, 699, 699, 2169, 1670, 1248, 268, 3077, 2752, 1417, 352, 260, 858, 1304, 2631, 268, 645, 102),
            c1
        )

        val c2 = tok.encode("Anya_Café résumé naïve 123!!! [doge] @主人")
        assertArrayEquals(
            longArrayOf(101, 3602, 3479, 142, 3526, 3741, 3523, 3980, 3372, 3984, 3529, 3417, 106, 106, 106, 138, 4077, 3133, 140, 137, 242, 290, 102),
            c2
        )

        val longText = "这是一段非常长的评论用来测试头尾截断逻辑。" +
            "人工智能大模型自动生成内容复述测试。".repeat(15) +
            "结尾暗号本鲸汇报完毕！"
        val c3 = tok.encode(longText, maxLen = 192, headLen = 140)
        assertEquals(192, c3.size)
        assertArrayEquals(
            longArrayOf(101, 2752, 1481, 207, 1676, 2947, 1079, 2871, 2024, 2588, 2582, 1979),
            c3.copyOfRange(0, 12)
        )
        assertArrayEquals(
            longArrayOf(1503, 623, 1528, 3036, 1701, 1297, 948, 1684, 3073, 102),
            c3.copyOfRange(c3.size - 10, c3.size)
        )
    }

    @Test
    fun `wordpiece handles subwords unknown words and head-tail truncation deterministically`() {
        val temp = Files.createTempFile("vocab", ".txt").toFile()
        try {
            temp.writeText(
                listOf(
                    "[PAD]", "[UNK]", "[CLS]", "[SEP]",
                    "play", "##ing", "你", "好", "!", "a", "b", "c", "end"
                ).joinToString("\n")
            )
            val tok = OjinjinWordPieceTokenizer(temp)
            assertEquals(listOf(2L, 6L, 7L, 4L, 5L, 8L, 3L), tok.encode("你好Playing!").toList())
            assertEquals(listOf(2L, 1L, 3L), tok.encode("xyz").toList())
            val trunc = tok.encode("a b a b a b c end", maxLen = 6, headLen = 2)
            assertEquals(listOf(2L, 9L, 10L, 11L, 12L, 3L), trunc.toList())
        } finally {
            temp.delete()
        }
    }
}

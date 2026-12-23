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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CacByteFallbackTokenizerTest {

    @Test
    fun `byte fallback preserves lowercase parity and maps unknown spans to utf8 bytes without UNK`() {
        val dir = Files.createTempDirectory("cac_tok_test").toFile()
        try {
            val vocabLines = listOf(
                "[PAD]", "[UNK]", "[CLS]", "[SEP]",
                "你", "好", "站", "b", "blender", "render", "##er", "!"
            )
            File(dir, "vocab.txt").writeText(vocabLines.joinToString("\n"))

            val v03Tok = CacByteFallbackTokenizer.load(dir, byteFallback = true, byteOffset = 21128)
            // "AI" (uppercase) -> UTF-8 bytes 0x41, 0x49 mapped to 21128+65, 21128+73 (zero UNK)
            // Astral emoji "🫠" (U+1FAE0 -> 4 UTF-8 bytes F0 9F AB A0) -> 4 byte tokens, zero UNK
            val encodedV03 = v03Tok.encodeIds("AI B站 🫠!")
            assertFalse(encodedV03.any { it == v03Tok.unkId.toLong() })
            assertEquals(2L, encodedV03.first())
            assertEquals(3L, encodedV03.last())
            assertTrue(encodedV03.contains(21128L + 'A'.code))
            assertTrue(encodedV03.contains(21128L + 'I'.code))
            assertTrue(encodedV03.contains(21128L + 'B'.code))
            assertTrue(encodedV03.contains(6L)) // "站"
            assertTrue(encodedV03.contains(21128L + 0xF0))
            assertTrue(encodedV03.contains(21128L + 0xA0))

            // v0.2 mode (byteFallback = false) emits [UNK] on uppercase "AI" when vocab lacks it
            val v02Tok = CacByteFallbackTokenizer.load(dir, byteFallback = false, byteOffset = 21128)
            val encodedV02 = v02Tok.encodeIds("AI 好")
            assertArrayEquals(longArrayOf(2L, 1L, 5L, 3L), encodedV02)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `prepareText normalizes NFKC collapses spaces and truncates head plus tail`() {
        val nfkc = CacByteFallbackTokenizer.prepareText("  Ｂ站\u3000AI\n\t测试  ", maxLen = 192, headChars = 140, tailChars = 50)
        assertEquals("B站 AI 测试", nfkc)

        val raw = "A".repeat(145) + "M".repeat(20) + "Z".repeat(60)
        val trunc = CacByteFallbackTokenizer.prepareText(raw, maxLen = 192, headChars = 140, tailChars = 50)
        assertEquals(191, trunc.length)
        assertTrue(trunc.startsWith("A".repeat(140) + " "))
        assertTrue(trunc.endsWith("Z".repeat(50)))
    }

    @Test
    fun `packLengthBuckets groups and sorts by tightest bucket`() {
        val buckets = CacByteFallbackTokenizer.packLengthBuckets(
            lengths = intArrayOf(150, 12, 48, 8, 90, 200),
            maxBatch = 2,
            boundaries = intArrayOf(32, 64, 128, 192)
        )
        assertEquals(5, buckets.size)
        assertArrayEquals(intArrayOf(3, 1), buckets[0]) // <=32: len 8, 12
        assertArrayEquals(intArrayOf(2), buckets[1])    // <=64: len 48
        assertArrayEquals(intArrayOf(4), buckets[2])    // <=128: len 90
        assertArrayEquals(intArrayOf(0), buckets[3])    // <=192: len 150
        assertArrayEquals(intArrayOf(5), buckets[4])    // >192: len 200
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AtomicJsonCacheTest {

    fun `valid payload replaces cache`() {
        withTempDirectory { directory ->
            val target = File(directory, "adapter.json").apply { writeText("old") }

            assertTrue(AtomicJsonCache.write(target, "new") { it == "new" })
            assertEquals("new", target.readText())
            assertTrue(directory.listFiles().orEmpty().none { it.name.startsWith(".adapter.json.tmp-") })
        }
    }

    fun `rejected payload preserves previous cache`() {
        withTempDirectory { directory ->
            val target = File(directory, "adapter.json").apply { writeText("old") }

            assertFalse(AtomicJsonCache.write(target, "broken") { false })
            assertEquals("old", target.readText())
            assertTrue(directory.listFiles().orEmpty().none { it.name.startsWith(".adapter.json.tmp-") })
        }
    }

    private fun withTempDirectory(block: (File) -> Unit) {
        val directory = Files.createTempDirectory("atomic-json-cache").toFile()
        try {
            block(directory)
        } finally {
            directory.deleteRecursively()
        }
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (AtomicJsonCacheTest) -> Unit) {
            val s = AtomicJsonCacheTest()
            block(s)
        }
        runIsolated { s -> s.`valid payload replaces cache`() }
        runIsolated { s -> s.`rejected payload preserves previous cache`() }
    }
}

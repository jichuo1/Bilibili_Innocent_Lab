// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files

class RoamingCompatHookTest {

    @Test
    fun parseAndPatchHookInfoPreserveFixed64AndFixed32FieldsAndRejectTruncatedInputs() {
        val tempFile = Files.createTempFile("hookinfo", ".pb").toFile()
        try {
            val nameBytes = "1b179ff858".toByteArray(Charsets.UTF_8)
            val fixed64Tag = RoamingCompatHook.writeVarint((9L shl 3) or 1L)
            val fixed64Bytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
            val fixed32Tag = RoamingCompatHook.writeVarint((10L shl 3) or 5L)
            val fixed32Bytes = byteArrayOf(9, 10, 11, 12)
            val payload = ByteArrayOutputStream().apply {
                write(RoamingCompatHook.writeVarint(1L shl 3))
                write(RoamingCompatHook.writeVarint(1000L))
                write(RoamingCompatHook.writeVarint(3L shl 3))
                write(RoamingCompatHook.writeVarint(9180300L))
                write(RoamingCompatHook.writeVarint(4L shl 3))
                write(RoamingCompatHook.writeVarint(1430L))
                write(RoamingCompatHook.writeVarint((5L shl 3) or 2L))
                write(RoamingCompatHook.writeVarint(nameBytes.size.toLong()))
                write(nameBytes)
                write(fixed64Tag)
                write(fixed64Bytes)
                write(fixed32Tag)
                write(fixed32Bytes)
            }.toByteArray()
            tempFile.writeBytes(payload)

            val parsed = assertNotNull(RoamingCompatHook.parseHookInfo(tempFile)).let {
                RoamingCompatHook.parseHookInfo(tempFile)!!
            }
            assertEquals(1000L, parsed.lastUpdateTime)
            assertEquals(9180300, parsed.clientVersionCode)
            assertEquals(1430, parsed.moduleVersionCode)
            assertEquals("1b179ff858", parsed.moduleVersionName)
            assertTrue(parsed.hasHookData)

            assertTrue(RoamingCompatHook.patchHookInfo(tempFile, parsed, 9230100))
            val patched = RoamingCompatHook.parseHookInfo(tempFile)!!
            assertEquals(9230100, patched.clientVersionCode)
            assertEquals(1430, patched.moduleVersionCode)
            assertEquals("1b179ff858", patched.moduleVersionName)
            assertTrue(patched.hasHookData)
            val patchedBytes = tempFile.readBytes()
            val tail = fixed64Tag + fixed64Bytes + fixed32Tag + fixed32Bytes
            assertTrue(patchedBytes.copyOfRange(patchedBytes.size - tail.size, patchedBytes.size).contentEquals(tail))

            // Truncated fixed64, truncated fixed32, and negative varint length are rejected safely.
            tempFile.writeBytes(fixed64Tag + byteArrayOf(1, 2, 3))
            assertNull(RoamingCompatHook.parseHookInfo(tempFile))
            assertFalse(RoamingCompatHook.patchHookInfo(tempFile, parsed, 9230100))

            tempFile.writeBytes(fixed32Tag + byteArrayOf(1, 2))
            assertNull(RoamingCompatHook.parseHookInfo(tempFile))
            assertFalse(RoamingCompatHook.patchHookInfo(tempFile, parsed, 9230100))

            val negLenTag = RoamingCompatHook.writeVarint((2L shl 3) or 2L)
            val negLen = RoamingCompatHook.writeVarint(-1L)
            tempFile.writeBytes(negLenTag + negLen)
            assertNull(RoamingCompatHook.parseHookInfo(tempFile))
        } finally {
            tempFile.delete()
        }
    }
}

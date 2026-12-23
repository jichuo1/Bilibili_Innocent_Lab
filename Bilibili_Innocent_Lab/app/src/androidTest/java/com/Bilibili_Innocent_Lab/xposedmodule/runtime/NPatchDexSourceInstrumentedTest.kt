// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.*
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameInterpolationNative
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NPatchRuntimeProfiles
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.LspatchRuntimeProfiles
import dalvik.system.DexClassLoader
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/** 显式只读已安装宿主的原版来源；真实 ART/DexMeguviz 契约，不注册 Hook 或修改账号配置。 */
@RunWith(AndroidJUnit4::class)
class NPatchDexSourceInstrumentedTest {
    @Test fun originalApkFingerprintAndNativeDexQueryAgree() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("verifyDexSource") == "true")
        assertTrue(NPatchRuntimeProfiles.read(InstrumentationRegistry.getInstrumentation().targetContext).markerPresent)
        verifyOriginal("npatch")
    }

    @Test fun lspatchOriginalApkFingerprintAndNativeDexQueryAgree() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("verifyLspatchDexSource") == "true")
        assertTrue(LspatchRuntimeProfiles.read(InstrumentationRegistry.getInstrumentation().targetContext).modern)
        verifyOriginal("lspatch")
    }

    private fun verifyOriginal(carrier: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        @Suppress("DEPRECATION")
        val info = requireNotNull(context.packageManager.getPackageInfo("tv.danmaku.bili", 0).applicationInfo)
        val directory = File(context.codeCacheDir, "bil-host-dex-proof")
        val source = requireNotNull(DexSourceFingerprint.inspect(info, directory, materializeArchiveView = true))
        val original = File(source.codePaths.single())
        assertEquals(directory.canonicalFile, original.parentFile.canonicalFile)
        assertFalse(original.canWrite())
        ZipFile(info.sourceDir).use { zip ->
            val entry = requireNotNull(zip.getEntry("assets/$carrier/origin.apk"))
            assertEquals(entry.size, original.length())
            assertArrayEquals(zip.getInputStream(entry).use(::digest), original.inputStream().use(::digest))
            assertTrue(source.dexEntryCount > zip.entries().asSequence().count { it.name.matches(Regex("classes[0-9]*\\.dex")) })
        }
        assertEquals(DexSourceFingerprint.inspectCodePaths(listOf(original.path))?.value, source.value)
        val loader = DexClassLoader(original.path, context.codeCacheDir.path, null, ClassLoader.getSystemClassLoader())
        val isolateNativeFailure = InstrumentationRegistry.getArguments().getString("verifyNativeIsolation") == "true"
        if (isolateNativeFailure) {
            // Fail only optional frame preparation in the instrumentation process; no host state is changed.
            assertEquals(FrameInterpolationNative.Status.UNSUPPORTED_ABI, FrameInterpolationNative.prepare("x86_64"))
        }
        val query = DexAssistQuery.PLAYER_DEFAULT_QUALITY
        val result = DexMeguvizAssistEngine.resolveAll(setOf(query), source.codePaths, loader).getValue(query)
        assertTrue("Native DexMeguviz did not resolve original host code: $result", result is DexAssistResult.Candidates)
        assertTrue((result as DexAssistResult.Candidates).methods.isNotEmpty())
        if (isolateNativeFailure) {
            assertNotEquals(FrameInterpolationNative.Status.READY, FrameInterpolationNative.status)
            assertEquals("AVAILABLE", DexMeguvizAssistEngine.nativeAvailability())
        }
        instrumentation.sendStatus(0, Bundle().apply {
            putString("stream", "\n$carrier original DEX: count=${source.dexEntryCount}; " +
                "fingerprint=${source.value}; original bytes matched; native query passed\n")
        })
    }

    private fun digest(input: InputStream): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            sha.update(buffer, 0, read)
        }
        return sha.digest()
    }
}

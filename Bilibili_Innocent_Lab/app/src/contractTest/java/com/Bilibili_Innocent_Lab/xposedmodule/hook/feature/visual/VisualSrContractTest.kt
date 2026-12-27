// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner
import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * 视频超分（`hook/feature/visual/`）资产完整性、JNI/ProGuard、GL 清理与死 SPI 防回归契约。
 */
class VisualSrContractTest {

    @Test
    fun bundledModelAndShaderAssetsMatchPinnedHashesAndBuildPackaging() {
        val weightsFile = File(SourceContract.projectRoot(), "app/src/main/resources/bil_sr/auto_cls_weights.bin")
        assertTrue("auto_cls_weights.bin missing", weightsFile.isFile)
        val weightsBytes = weightsFile.readBytes()
        assertEquals(985_733L, weightsBytes.size.toLong())
        val weightsSha = sha256Hex(weightsBytes)
        assertEquals(EXPECTED_CLS_WEIGHTS_SHA256, weightsSha)

        val classifierSource = SourceContract.read("hook/feature/visual/AutoSrSceneClassifier.kt")
        assertTrue(classifierSource.contains("EXPECTED_BUNDLED_SHA256"))
        assertTrue(classifierSource.contains(EXPECTED_CLS_WEIGHTS_SHA256))

        val shaderGzFile = File(SourceContract.projectRoot(), "app/src/main/resources/bil_sr/anime_shaders.bin.gz")
        assertTrue("anime_shaders.bin.gz missing", shaderGzFile.isFile)
        val shaderGzBytes = shaderGzFile.readBytes()
        assertEquals(83_145L, shaderGzBytes.size.toLong())
        assertEquals(EXPECTED_SHADER_BUNDLE_GZ_SHA256, sha256Hex(shaderGzBytes))

        val rawShaderBytes = GZIPInputStream(ByteArrayInputStream(shaderGzBytes)).use { it.readBytes() }
        assertEquals(289_723, rawShaderBytes.size)
        assertEquals(EXPECTED_SHADER_BUNDLE_RAW_SHA256, sha256Hex(rawShaderBytes))

        val shadersSource = SourceContract.read("hook/feature/visual/VisualSrShaders.kt")
        assertTrue(shadersSource.contains("EXPECTED_RAW_SHA256 = \"$EXPECTED_SHADER_BUNDLE_RAW_SHA256\""))

        val appBuild = SourceContract.readRepoFile("app/build.gradle.kts")
        assertTrue(
            "app/build.gradle.kts must exclude bil_sr/** from R8/packaging duplicates as configured",
            appBuild.contains("\"bil_sr/**\"")
        )
        assertTrue(
            "app/build.gradle.kts must verify libinnocent_visual_sr_cls.so across ABIs",
            appBuild.contains("lib/\$it/libinnocent_visual_sr_cls.so")
        )
    }

    @Test
    fun standaloneNativeLibraryAndProguardKeepRemainDecoupledFromDanmakuWire() {
        val cmake = SourceContract.readRepoFile("app/src/main/cpp/CMakeLists.txt")
        assertTrue(cmake.contains("add_library(innocent_visual_sr_cls SHARED visual_sr_cls_jni.cpp)"))
        val visualTarget = cmake.after("add_library(innocent_visual_sr_cls SHARED visual_sr_cls_jni.cpp)")
        assertTrue(visualTarget.contains("-Wall -Wextra -Werror"))
        assertTrue(visualTarget.contains("-Wl,-z,max-page-size=16384"))

        val proguard = SourceContract.readRepoFile("app/proguard-rules.pro")
        assertTrue(
            proguard.contains("-keep class com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.AutoSrClsNative { *; }")
        )

        val nativeWrapper = KotlinSourceScanner.code(SourceContract.read("hook/feature/visual/AutoSrClsNative.kt"))
        assertTrue(nativeWrapper.contains("\"innocent_visual_sr_cls\""))
        assertFalse(
            "AutoSrClsNative must not couple to libinnocent_danmaku_wire.so",
            nativeWrapper.contains("innocent_danmaku_wire")
        )
    }

    @Test
    fun glPipelineShadersBridgeSafetyAndDeadSpiRemovalHold() {
        val shadersCode = KotlinSourceScanner.code(SourceContract.read("hook/feature/visual/VisualSrShaders.kt"))
        val sharpen1x = shadersCode.after("const val MWSR_SHARPEN_1X_FRAG").before("const val T1_FAST_ANTI_FLICKER_FRAG")
        assertFalse("MWSR_SHARPEN_1X_FRAG must not use texelFetch", sharpen1x.contains("texelFetch"))
        assertTrue("MWSR_SHARPEN_1X_FRAG must sample normalized UVs", sharpen1x.contains("texture(u_src,"))

        val oesEssl1 = shadersCode.after("const val OES_TO_2D_FRAG_ESSL1").before("const val BLIT_2D_FRAG")
        assertTrue(oesEssl1.contains("#version 100"))
        assertTrue(oesEssl1.contains("GL_OES_EGL_image_external"))
        assertTrue(oesEssl1.contains("texture2D("))

        val pipeline = SourceContract.read("hook/feature/visual/VisualSrGlPipeline.kt")
        val release = pipeline.after("fun release() {").before("private fun executeFromLrToScreen(")
        assertTrue(release.contains("autoController?.release()"))
        assertTrue(release.contains("glDeleteVertexArrays"))
        assertTrue(release.contains("glDeleteBuffers"))
        assertTrue(pipeline.contains("glDeleteFramebuffers"))
        assertTrue(pipeline.contains("glDeleteTextures"))
        assertTrue(pipeline.contains("glDeleteProgram"))

        val bridge = KotlinSourceScanner.code(SourceContract.read("hook/feature/visual/VisualSrOnlyBridge.kt"))
        assertTrue(bridge.contains("if (!srConfig.enabled || !display.isValid || !isCurrent()) return null"))
        assertTrue(bridge.contains("VisualStreamEligibility.isRuntimeEligible("))
        assertTrue(bridge.contains("VisualSurfaceTextureSizer.apply("))
        assertTrue(bridge.contains("VisualSurfaceTextureSizer.restore("))

        val deadSpiFile = File(SourceContract.projectRoot(), "plugin-api/src/main/kotlin/com/bilab/plugin/api/spi/PluginVisualSpi.kt")
        assertFalse("Dead PluginVisualSpi.kt must remain removed", deadSpiFile.exists())

        val scanTargets = SourceContract.allMainKotlinSources() + SourceContract.listRepoKotlinFiles("plugin-api/src/main")
        for ((rel, raw) in scanTargets) {
            val code = KotlinSourceScanner.code(raw)
            assertFalse("$rel must not revive PluginVisualEngineCatalog", code.contains("PluginVisualEngineCatalog"))
            assertFalse("$rel must not revive VisualEnhancementRegistry", code.contains("VisualEnhancementRegistry"))
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val EXPECTED_CLS_WEIGHTS_SHA256 =
            "d5c1c62993f49834858c5bde0d2c7df5f7e41a6eb964095d70d77c8331917df8"
        const val EXPECTED_SHADER_BUNDLE_GZ_SHA256 =
            "112c21d6b0c74406d411b8f5e696b3d66a44d99014aea0bf94ff518b7032279a"
        const val EXPECTED_SHADER_BUNDLE_RAW_SHA256 =
            "78db9a48ed9d1a2306826d7dc32d5b95920e6c2377561527320255586b7c1903"
    }
}

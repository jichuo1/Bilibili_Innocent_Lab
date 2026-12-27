// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner
import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog.CoreFeatureConflictCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog.FeatureSuspensionMode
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
    fun pluginModelAndCoreShaderAssetsMatchPinnedHashesAndBuildPackaging() {
        val projectRoot = SourceContract.projectRoot()
        val pluginWeightsFile = File(projectRoot, "plugins/visual-sr-cls/src/main/models/auto_cls_weights.bin")
        assertTrue("plugin auto_cls_weights.bin missing", pluginWeightsFile.isFile)
        val weightsBytes = pluginWeightsFile.readBytes()
        assertEquals(985_733L, weightsBytes.size.toLong())
        assertEquals(EXPECTED_CLS_WEIGHTS_SHA256, sha256Hex(weightsBytes))

        val pluginClassifierSource = KotlinSourceScanner.code(
            SourceContract.readRepoFile("plugins/visual-sr-cls/src/main/kotlin/com/bilab/plugin/visual/srcls/AutoSrSceneClassifier.kt")
        )
        assertTrue(pluginClassifierSource.contains("EXPECTED_BUNDLED_SHA256"))
        assertTrue(pluginClassifierSource.contains(EXPECTED_CLS_WEIGHTS_SHA256))
        assertTrue(pluginClassifierSource.contains("fun loadFromFile("))
        assertTrue(pluginClassifierSource.contains("MessageDigest.isEqual"))
        assertTrue(pluginClassifierSource.contains("SoftReference"))

        listOf(
            "app/src/main/resources/bil_sr/auto_cls_weights.bin",
            "app/src/main/cpp/visual_sr_cls_jni.cpp",
            "app/src/main/java/com/Bilibili_Innocent_Lab/xposedmodule/hook/feature/visual/AutoSrClsNative.kt",
            "app/src/main/java/com/Bilibili_Innocent_Lab/xposedmodule/hook/feature/visual/AutoSrSceneClassifier.kt",
            "app/src/test/resources/visual_sr/golden_vectors_mini.json"
        ).forEach { rel ->
            assertFalse("core :app must not retain migrated asset/source $rel", File(projectRoot, rel).exists())
        }

        val shaderGzFile = File(projectRoot, "app/src/main/resources/bil_sr/anime_shaders.bin.gz")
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
        assertFalse(
            "app/build.gradle.kts must no longer require libinnocent_visual_sr_cls.so in core APK",
            appBuild.contains("lib/\$it/libinnocent_visual_sr_cls.so")
        )
        assertTrue(
            "app/build.gradle.kts must still verify libinnocent_danmaku_wire.so across ABIs",
            appBuild.contains("lib/\$it/libinnocent_danmaku_wire.so")
        )
        listOf(
            "endsWith(\"/libinnocent_visual_sr_cls.so\")",
            "endsWith(\"/libbil_visual_sr_cls.so\")",
            "\"auto_cls_weights.bin\"",
            "\"Lcom/Bilibili_Innocent_Lab/xposedmodule/hook/feature/visual/AutoSrClsNative;\"",
            "\"Lcom/Bilibili_Innocent_Lab/xposedmodule/hook/feature/visual/AutoSrSceneClassifier;\"",
            "\"Lcom/bilab/plugin/visual/srcls/\""
        ).forEach { marker ->
            assertTrue("VerifyMediaApk must forbid $marker", appBuild.contains(marker))
        }

        val pluginBuild = SourceContract.readRepoFile("plugins/visual-sr-cls/build.gradle.kts")
        assertTrue(pluginBuild.contains("libbil_visual_sr_cls.so"))
        assertTrue(pluginBuild.contains("auto_cls_weights.bin"))
        assertTrue(pluginBuild.contains("985_733L"))
        assertTrue(pluginBuild.contains(EXPECTED_CLS_WEIGHTS_SHA256))
        assertTrue(pluginBuild.contains("\\\"targetProcesses\\\":[\\\"MAIN\\\",\\\"IJK_SERVICE\\\"]"))
        assertTrue(pluginBuild.contains("\\\"accessMode\\\":\\\"OBSERVE\\\""))
        assertTrue(pluginBuild.contains("\\\"processes\\\":[\\\"MAIN\\\",\\\"IJK_SERVICE\\\"]"))
    }

    @Test
    fun standaloneNativeLibraryAndProguardKeepRemainDecoupledFromDanmakuWire() {
        val appCmake = SourceContract.readRepoFile("app/src/main/cpp/CMakeLists.txt")
        assertFalse("core CMakeLists must not build innocent_visual_sr_cls", appCmake.contains("innocent_visual_sr_cls"))
        assertFalse("core CMakeLists must not build bil_visual_sr_cls", appCmake.contains("bil_visual_sr_cls"))
        assertTrue(appCmake.contains("add_library(innocent_danmaku_wire SHARED danmaku_wire_jni.cpp)"))

        val pluginCmake = SourceContract.readRepoFile("plugins/visual-sr-cls/src/main/cpp/CMakeLists.txt")
        assertTrue(pluginCmake.contains("add_library(bil_visual_sr_cls SHARED visual_sr_cls_jni.cpp)"))
        val visualTarget = pluginCmake.after("add_library(bil_visual_sr_cls SHARED visual_sr_cls_jni.cpp)")
        assertTrue(visualTarget.contains("-Wall -Wextra -Werror"))
        assertTrue(visualTarget.contains("-Wl,-z,max-page-size=16384"))

        val proguard = SourceContract.readRepoFile("app/proguard-rules.pro")
        assertFalse("app/proguard-rules.pro must drop removed AutoSrClsNative keep", proguard.contains("AutoSrClsNative"))
        assertTrue(proguard.contains("-keep class com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.danmakuwire.DanmakuWireNative { *; }"))

        val nativeWrapper = KotlinSourceScanner.code(
            SourceContract.readRepoFile("plugins/visual-sr-cls/src/main/kotlin/com/bilab/plugin/visual/srcls/AutoSrClsNative.kt")
        )
        assertTrue(nativeWrapper.contains("\"bil_visual_sr_cls\""))
        assertTrue(nativeWrapper.contains("canonicalFile"))
        assertTrue(nativeWrapper.contains("findLibrary("))
        assertFalse("AutoSrClsNative must not reference legacy library name", nativeWrapper.contains("innocent_visual_sr_cls"))
        assertFalse(
            "AutoSrClsNative must not couple to libinnocent_danmaku_wire.so",
            nativeWrapper.contains("innocent_danmaku_wire")
        )

        val pluginEntry = KotlinSourceScanner.code(
            SourceContract.readRepoFile("plugins/visual-sr-cls/src/main/kotlin/com/bilab/plugin/visual/srcls/VisualSrClsPluginEntry.kt")
        )
        listOf("PluginSrSceneClassifier", "VisualSrClsPluginFactory", "AutoSrSceneClassifier", "AutoSrClsNative", "auto_cls_weights").forEach { leaked ->
            assertFalse("root DEX VisualSrClsPluginEntry must not reference $leaked", pluginEntry.contains(leaked))
        }
        assertTrue(pluginEntry.contains("PluginCapabilityAccessMode.OBSERVE"))
        assertTrue(pluginEntry.contains("PluginProcessScope.MAIN"))
        assertTrue(pluginEntry.contains("PluginProcessScope.IJK_SERVICE"))

        for ((rel, raw) in SourceContract.allMainKotlinSources()) {
            val code = KotlinSourceScanner.code(raw)
            assertFalse("$rel must not reference removed AutoSrClsNative", code.contains("AutoSrClsNative"))
            assertFalse("$rel must not reference removed AutoSrSceneClassifier", code.contains("AutoSrSceneClassifier"))
            assertFalse("$rel must not reference legacy innocent_visual_sr_cls", code.contains("innocent_visual_sr_cls"))
            assertFalse("$rel must not import com.bilab.plugin.visual.srcls", code.contains("import com.bilab.plugin.visual.srcls"))
            assertFalse("$rel must not embed descriptor Lcom/bilab/plugin/visual/srcls/", code.contains("Lcom/bilab/plugin/visual/srcls/"))
            if (rel != "hook/feature/visual/VisualSrClsPluginProvider.kt") {
                assertFalse("$rel must not couple directly to com.bilab.plugin.visual.srcls", code.contains("com.bilab.plugin.visual.srcls"))
            }
        }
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
        assertTrue(bridge.contains("val hdrAllowed = hdrConfig.enabled && backingSurfaceTexture == null"))
        assertTrue(bridge.contains("if ((!srConfig.enabled && !hdrAllowed) || !display.isValid || !isCurrent()) return null"))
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
            assertFalse("$rel must not revive VisualEngineDescriptor", code.contains("VisualEngineDescriptor"))
            assertFalse("$rel must not revive VisualCapabilityKind", code.contains("VisualCapabilityKind"))
            assertFalse("$rel must not revive VisualSceneTag", code.contains("VisualSceneTag"))
            assertFalse("$rel must not revive VisualCostTier", code.contains("VisualCostTier"))
        }
    }

    @Test
    fun autoHdrPipelineSafetyApiGuardsUiDisciplineAndGovernanceHold() {
        val hdrConfig = KotlinSourceScanner.code(SourceContract.read("hook/feature/visual/VisualHdrConfig.kt"))
        assertTrue(hdrConfig.contains("val enabled: Boolean = false"))
        assertTrue(hdrConfig.contains("val scope: VisualHdrScope = VisualHdrScope.FULLSCREEN_ONLY"))
        assertTrue(hdrConfig.contains("val strength: VisualHdrStrength = VisualHdrStrength.STANDARD"))
        assertTrue(hdrConfig.contains(".coerceIn(1.0f, base)"))
        assertFalse(hdrConfig.contains("PluginVisual"))

        val hdrPass = KotlinSourceScanner.code(SourceContract.read("hook/feature/visual/VisualHdrGlPass.kt"))
        assertFalse("VisualHdrGlPass must not call glFinish", hdrPass.contains("glFinish"))
        assertFalse("VisualHdrGlPass must not call glReadPixels", hdrPass.contains("glReadPixels"))
        assertTrue(hdrPass.contains("if (u_reset > 0.5)"))
        assertTrue(hdrPass.contains("out highp vec4 fragColor;"))
        assertTrue(hdrPass.contains("GLES30.GL_RGBA8"))
        assertTrue(hdrPass.contains("freezeTemporal: Boolean = false"))
        assertTrue(hdrPass.contains("GLES30.glDeleteTextures"))
        assertTrue(hdrPass.contains("GLES30.glDeleteFramebuffers"))
        assertTrue(hdrPass.contains("GLES30.glDeleteProgram"))
        assertTrue(hdrPass.contains("GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)"))

        val srPolicy = KotlinSourceScanner.code(SourceContract.read("hook/feature/visual/VisualSrPolicy.kt"))
        assertTrue(srPolicy.contains("internal fun isDolbyVision("))
        assertTrue(srPolicy.contains("\"video/dolby-vision\""))
        assertTrue(srPolicy.contains("FrameMediaPolicy.Transfer.LINEAR"))
        assertTrue(srPolicy.contains("if (isDolbyVision(s)) return true"))

        val eligibility = KotlinSourceScanner.code(SourceContract.read("hook/feature/visual/VisualStreamEligibility.kt"))
        assertTrue(eligibility.contains("hdrActive: Boolean = false"))
        assertTrue(eligibility.contains("\"dolby\""))

        val pipeline = KotlinSourceScanner.code(SourceContract.read("hook/feature/visual/VisualSrGlPipeline.kt"))
        assertTrue(pipeline.contains("GLES30.glBlitFramebuffer("))
        assertTrue(pipeline.contains("fun resetSrTemporalHistory()"))
        assertTrue(pipeline.contains("fun resetHdrTemporalHistory()"))
        assertTrue(pipeline.contains("freezeTemporal: Boolean = true"))

        val caps = KotlinSourceScanner.code(SourceContract.read("hook/feature/visual/VisualHdrCapabilities.kt"))
        assertTrue(caps.contains("Build.VERSION_CODES.UPSIDE_DOWN_CAKE"))
        assertTrue(caps.contains("Build.VERSION_CODES.VANILLA_ICE_CREAM"))
        assertTrue(caps.contains("fun cachedDisplaySupportsHdr("))
        assertTrue(caps.contains("WeakReference(surfaceView)"))
        assertTrue(caps.contains("catch (_: LinkageError)"))

        val egl = KotlinSourceScanner.code(SourceContract.read("hook/feature/interpolation/FrameQcomEgl.kt"))
        assertTrue(egl.contains("private val failedColorSpaces = mutableSetOf<SurfaceColorSpace>()"))
        assertTrue(egl.contains("EGL14.eglGetError()"))
        assertTrue(egl.contains("internal const val HDR10_MASTERING_MAX_NITS = 1000"))
        assertTrue(egl.contains("internal const val HDR10_MAX_CLL_NITS = 1000"))
        assertTrue(egl.contains("internal const val HDR10_MAX_FALL_NITS = 350"))

        val presenter = KotlinSourceScanner.code(SourceContract.read("ui/activity/PlayerAutoHdrPresenter.kt"))
        assertFalse("PlayerAutoHdrPresenter must not use enum ordinal", presenter.contains(".ordinal"))
        assertFalse("PlayerAutoHdrPresenter must not hardcode px line spacing", presenter.contains("setLineSpacing(6f,"))
        assertTrue(presenter.contains("setLineSpacing(3.dp.toFloat(), 1f)"))
        assertTrue(presenter.contains("VisualHdrCapabilities.displaySupportsHdr("))
        assertTrue(presenter.contains("R.string.player_auto_hdr_display_unsupported_hint"))
        assertTrue(presenter.contains("SettingsCatalog.ID_PLAYER_AUTO_HDR_SCOPE"))
        assertTrue(presenter.contains("SettingsCatalog.ID_PLAYER_AUTO_HDR_STRENGTH"))
        assertTrue(presenter.contains("bindFavoriteSwitch(this, enabledKey, directToggle = true)"))

        val dialogs = KotlinSourceScanner.code(SourceContract.read("ui/activity/PlayerPickerDialogs.kt"))
        assertFalse("PlayerPickerDialogs must not use enum ordinal", dialogs.contains(".ordinal"))
        assertTrue(dialogs.contains("internal fun MainActivity.showAutoHdrScopeDialog("))
        assertTrue(dialogs.contains("internal fun MainActivity.showAutoHdrStrengthDialog("))

        val conflict = CoreFeatureConflictCatalog.spec("player.auto_hdr")
        assertTrue("CoreFeatureConflictCatalog must register player.auto_hdr", conflict != null)
        assertEquals("player_ui", conflict!!.domainKey)
        assertEquals(FeatureSuspensionMode.COLD_ONLY, conflict.mode)
    }

    @Test
    fun autoClassifierPluginBridgeDegradesCleanlyWithoutPassthroughReadbackAndClosesOnWorker() {
        val pipeline = KotlinSourceScanner.code(SourceContract.read("hook/feature/visual/VisualSrGlPipeline.kt"))
        val modeLabel = pipeline.after("fun activeModeLabel(): String {").before("return ")
        // Keep full activeModeLabel window independent of internal return ordering.
        assertTrue(pipeline.contains("if (ctrl == null || ctrl.isDegraded) \"auto->live(\$tier)\" else \"auto:\$scene(\$tier)\""))
        assertTrue(modeLabel.contains("if (config.mode == VisualSrMode.AUTO)"))
        val execute = pipeline.after("private fun executeFromLrToScreen(").before("if (isPassthrough) {")
        assertTrue(
            "reconcileAutoClassifierProvider must run before PASSTHROUGH early return",
            execute.contains("reconcileAutoClassifierProvider(allowAttach = !isPassthrough)")
        )
        val reconcile = pipeline.after("internal fun reconcileAutoClassifierProvider(").before("private fun createAndPrepareAutoController(")
        assertTrue(reconcile.contains("bootstrapSettled ?: VisualSrClsProviderBridge.isBootstrapSettled()"))
        assertTrue(reconcile.contains("logAutoDegradedOnce(\"not_installed\")"))
        assertTrue(reconcile.contains("sr.auto.waiting_bootstrap"))
        assertTrue(reconcile.contains("attemptedClsProvider === activeProvider"))

        val controller = KotlinSourceScanner.code(SourceContract.read("hook/feature/visual/VisualSrAutoClassifierController.kt"))
        assertTrue(controller.contains("PluginSrScenePrediction.STATUS_TRANSITION"))
        assertTrue(controller.contains("PluginSrScenePrediction.STATUS_CLOSED"))
        assertTrue(controller.contains("PluginSrScenePrediction.STATUS_INFERENCE_ERROR"))
        val release = controller.after("fun release() {").before("private fun releaseGl() {")
        assertTrue(release.contains("HostThreadGuard.run("))
        val workerBlock = release.after("HostThreadGuard.run(\"visual.sr.auto_cls.release\") {")
        assertTrue(
            "classifier session must close before HandlerThread.quitSafely()",
            workerBlock.indexOf("closeSessionOnWorker()") in 0 until workerBlock.indexOf("thread.quitSafely()")
        )

        val provider = KotlinSourceScanner.code(SourceContract.read("hook/feature/visual/VisualSrClsPluginProvider.kt"))
        assertTrue(provider.contains("OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID = \"com.bilab.plugin.visual.sr_cls\""))
        assertTrue(provider.contains("VISUAL_SR_CLS_CAPABILITY_ID = \"host.media.visual_sr_cls\""))
        assertTrue(provider.contains("RESTART_REQUIRED"))
        assertTrue(provider.contains("enteredNativeInit = true"))
        assertTrue(provider.contains("fun releaseIfIdle(): Boolean"))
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

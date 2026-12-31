// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.frame.rife

import com.bilab.plugin.api.model.PluginApiVersion
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameRifePluginTest {

    private companion object {
        const val PRECISION_FP16_MATH32 = 10
        const val PRECISION_FP32_LEGACY = 20
        const val EXEC_ADAPTIVE_FLOW = 1
        const val EXEC_SEPARATE_WARP = 2
        const val EXEC_RAW_GPU_INPUT = 4
        const val EXEC_GPU_IO_DISABLED = 8
        const val GUARD_STATIC_DETAIL = 16
        const val GUARD_MOTION = 32
        const val OPT_V422_RECOMMENDED = 0x1F
        const val OPT_FOLD_CONV_BETA = 0x04
        const val OPT_PRUNE_IDENTITY = 0x08

        const val VULKAN_OPT_FLAGS = 1 or 4 or 8 or 32 or 128 // fp16, flowScale=4, gpuIo, fusedWarp, adaptiveFlow
    }

    @Test
    fun entryManifestMatchesPackagedCompatibilityContract() {
        val manifest = FrameRifePluginEntry().manifest
        assertEquals(FrameRifePluginEntry.PLUGIN_ID, manifest.id)
        assertEquals(7, manifest.versionCode)
        assertEquals("1.1.1", manifest.versionName)
        assertEquals("QCOM & RIFE v4.22 Lite Frame Interpolation", manifest.displayName)
        assertEquals(PluginTier.SIGNED_CODE, manifest.tier)
        assertEquals(PluginApiVersion.CURRENT_API_LEVEL, manifest.minApiLevel)
        assertEquals(PluginApiVersion.CURRENT_API_LEVEL, manifest.maxApiLevel)
        assertEquals(1L, manifest.minHostVersionCode)
        assertEquals(
            setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED),
            manifest.permissions
        )
        assertEquals(
            setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE),
            manifest.targetProcesses
        )
    }

    @Test
    fun modelGateOnlyEnablesV422OptimizationsForMatchingDigestAndReducedVulkanGpuIo() {
        assertTrue(
            FrameRifeConfigPolicy.isRifeV422LiteModel(
                paramSize = FrameRifeConfigPolicy.RIFE_V422_LITE_PARAM_SIZE,
                paramSha256 = FrameRifeConfigPolicy.RIFE_V422_LITE_PARAM_SHA256.uppercase(),
                weightsSize = FrameRifeConfigPolicy.RIFE_V422_LITE_WEIGHTS_SIZE,
                weightsSha256 = FrameRifeConfigPolicy.RIFE_V422_LITE_WEIGHTS_SHA256
            )
        )
        assertFalse(
            FrameRifeConfigPolicy.isRifeV422LiteModel(
                paramSize = 16_532L,
                paramSha256 = "724569596bcd1e7b9fa50455c604777ebed99746d2ef40aa86e31b5725f1053c",
                weightsSize = 10_614_320L,
                weightsSha256 = "f334ed2260149ce0188a6dcf049844e8b0cdd912e01cbcfb63553157d2508958"
            )
        )

        // Reduced-scale Vulkan + GPU I/O + fused warp + matching v4.22-lite -> recommended flags
        assertEquals(
            OPT_V422_RECOMMENDED,
            FrameRifeConfigPolicy.selectOptimizationFlags(
                backendNativeValue = FrameRifeConfigPolicy.BACKEND_VULKAN,
                flags = VULKAN_OPT_FLAGS,
                isV422LiteModel = true,
                optV422Recommended = OPT_V422_RECOMMENDED,
                optFoldConvBeta = OPT_FOLD_CONV_BETA,
                optPruneIdentityOps = OPT_PRUNE_IDENTITY
            )
        )
        // Vulkan without reduced-scale fused GPU I/O -> safe graph-folding subset only
        assertEquals(
            OPT_FOLD_CONV_BETA or OPT_PRUNE_IDENTITY,
            FrameRifeConfigPolicy.selectOptimizationFlags(
                backendNativeValue = FrameRifeConfigPolicy.BACKEND_VULKAN,
                flags = 1, // fp16 only, flowScale=1, gpuIo=false
                isV422LiteModel = true,
                optV422Recommended = OPT_V422_RECOMMENDED,
                optFoldConvBeta = OPT_FOLD_CONV_BETA,
                optPruneIdentityOps = OPT_PRUNE_IDENTITY
            )
        )
        // Non-v4.22-lite model, CPU backend, and flags == 0 must skip optimization flags
        assertEquals(
            0,
            FrameRifeConfigPolicy.selectOptimizationFlags(
                backendNativeValue = FrameRifeConfigPolicy.BACKEND_VULKAN,
                flags = VULKAN_OPT_FLAGS,
                isV422LiteModel = false,
                optV422Recommended = OPT_V422_RECOMMENDED,
                optFoldConvBeta = OPT_FOLD_CONV_BETA,
                optPruneIdentityOps = OPT_PRUNE_IDENTITY
            )
        )
        assertEquals(
            0,
            FrameRifeConfigPolicy.selectOptimizationFlags(
                backendNativeValue = 0,
                flags = VULKAN_OPT_FLAGS,
                isV422LiteModel = true,
                optV422Recommended = OPT_V422_RECOMMENDED,
                optFoldConvBeta = OPT_FOLD_CONV_BETA,
                optPruneIdentityOps = OPT_PRUNE_IDENTITY
            )
        )
        assertEquals(
            0,
            FrameRifeConfigPolicy.selectOptimizationFlags(
                backendNativeValue = FrameRifeConfigPolicy.BACKEND_VULKAN,
                flags = 0,
                isV422LiteModel = true,
                optV422Recommended = OPT_V422_RECOMMENDED,
                optFoldConvBeta = OPT_FOLD_CONV_BETA,
                optPruneIdentityOps = OPT_PRUNE_IDENTITY
            )
        )
    }

    @Test
    fun linkageErrorOnConfigureExAndSetOptFlagsDegradesCleanlyWithoutHardFailing() {
        var legacyCalled = 0
        var optCalled = 0
        val diagnostics = mutableListOf<String>()

        val result = FrameRifeConfigPolicy.configureWithFallback(
            backendNativeValue = FrameRifeConfigPolicy.BACKEND_VULKAN,
            flags = VULKAN_OPT_FLAGS,
            isV422LiteModel = true,
            precisionFp16StorageFp32Math = PRECISION_FP16_MATH32,
            precisionFp32Legacy = PRECISION_FP32_LEGACY,
            execAdaptiveFlow = EXEC_ADAPTIVE_FLOW,
            execSeparateWarp = EXEC_SEPARATE_WARP,
            execRawGpuInput = EXEC_RAW_GPU_INPUT,
            execGpuIoDisabled = EXEC_GPU_IO_DISABLED,
            guardStaticDetail = GUARD_STATIC_DETAIL,
            guardMotion = GUARD_MOTION,
            optV422Recommended = OPT_V422_RECOMMENDED,
            optFoldConvBeta = OPT_FOLD_CONV_BETA,
            optPruneIdentityOps = OPT_PRUNE_IDENTITY,
            callConfigureEx = { _, _, _, _ -> throw UnsatisfiedLinkError("missing frameConfigureEx") },
            callConfigureLegacy = { raw ->
                legacyCalled++
                assertEquals(VULKAN_OPT_FLAGS, raw)
                0
            },
            callSetOptFlags = {
                optCalled++
                throw NoSuchMethodError("missing frameSetOptimizationFlags")
            },
            onDiagnostic = diagnostics::add
        )

        assertEquals(0, result)
        assertEquals(1, legacyCalled)
        assertEquals(1, optCalled)
        assertTrue(diagnostics.any { it.startsWith("configure_ex_linkage:") })
        assertTrue(diagnostics.any { it.startsWith("configure_fallback_legacy:") })
        assertTrue(diagnostics.any { it.startsWith("opt_flags_linkage:") })
    }

    @Test
    fun unsupportedFp16StorageRetriesFp32LegacyBeforeFallingBack() {
        val precisions = mutableListOf<Int>()
        var legacyCalled = 0
        var appliedOpt = -1
        val diagnostics = mutableListOf<String>()

        val result = FrameRifeConfigPolicy.configureWithFallback(
            backendNativeValue = FrameRifeConfigPolicy.BACKEND_VULKAN,
            flags = VULKAN_OPT_FLAGS,
            isV422LiteModel = true,
            precisionFp16StorageFp32Math = PRECISION_FP16_MATH32,
            precisionFp32Legacy = PRECISION_FP32_LEGACY,
            execAdaptiveFlow = EXEC_ADAPTIVE_FLOW,
            execSeparateWarp = EXEC_SEPARATE_WARP,
            execRawGpuInput = EXEC_RAW_GPU_INPUT,
            execGpuIoDisabled = EXEC_GPU_IO_DISABLED,
            guardStaticDetail = GUARD_STATIC_DETAIL,
            guardMotion = GUARD_MOTION,
            optV422Recommended = OPT_V422_RECOMMENDED,
            optFoldConvBeta = OPT_FOLD_CONV_BETA,
            optPruneIdentityOps = OPT_PRUNE_IDENTITY,
            callConfigureEx = { precision, flowScale, execFlags, guardFlags ->
                precisions += precision
                assertEquals(4, flowScale)
                assertEquals(EXEC_ADAPTIVE_FLOW, execFlags)
                assertEquals(GUARD_MOTION, guardFlags)
                if (precision == PRECISION_FP16_MATH32) FrameRifeConfigPolicy.STATUS_UNSUPPORTED_BACKEND else 0
            },
            callConfigureLegacy = {
                legacyCalled++
                0
            },
            callSetOptFlags = {
                appliedOpt = it
                0
            },
            onDiagnostic = diagnostics::add
        )

        assertEquals(0, result)
        assertEquals(listOf(PRECISION_FP16_MATH32, PRECISION_FP32_LEGACY), precisions)
        assertEquals(0, legacyCalled)
        assertEquals(OPT_V422_RECOMMENDED, appliedOpt)
        assertTrue("configure_ex_fp16_unsupported" in diagnostics)
    }

    @Test
    fun cpuAndZeroFlagsKeepMinimalChangeWithoutCallingExtendedApis() {
        var exCalls = 0
        var legacyCalls = 0
        var optCalls = 0

        val zeroResult = FrameRifeConfigPolicy.configureWithFallback(
            backendNativeValue = FrameRifeConfigPolicy.BACKEND_VULKAN,
            flags = 0,
            isV422LiteModel = true,
            precisionFp16StorageFp32Math = PRECISION_FP16_MATH32,
            precisionFp32Legacy = PRECISION_FP32_LEGACY,
            execAdaptiveFlow = EXEC_ADAPTIVE_FLOW,
            execSeparateWarp = EXEC_SEPARATE_WARP,
            execRawGpuInput = EXEC_RAW_GPU_INPUT,
            execGpuIoDisabled = EXEC_GPU_IO_DISABLED,
            guardStaticDetail = GUARD_STATIC_DETAIL,
            guardMotion = GUARD_MOTION,
            optV422Recommended = OPT_V422_RECOMMENDED,
            optFoldConvBeta = OPT_FOLD_CONV_BETA,
            optPruneIdentityOps = OPT_PRUNE_IDENTITY,
            callConfigureEx = { _, _, _, _ -> exCalls++; 0 },
            callConfigureLegacy = { legacyCalls++; 0 },
            callSetOptFlags = { optCalls++; 0 }
        )
        assertEquals(0, zeroResult)
        assertEquals(0, exCalls)
        assertEquals(0, legacyCalls)
        assertEquals(0, optCalls)

        val cpuResult = FrameRifeConfigPolicy.configureWithFallback(
            backendNativeValue = 0,
            flags = VULKAN_OPT_FLAGS,
            isV422LiteModel = true,
            precisionFp16StorageFp32Math = PRECISION_FP16_MATH32,
            precisionFp32Legacy = PRECISION_FP32_LEGACY,
            execAdaptiveFlow = EXEC_ADAPTIVE_FLOW,
            execSeparateWarp = EXEC_SEPARATE_WARP,
            execRawGpuInput = EXEC_RAW_GPU_INPUT,
            execGpuIoDisabled = EXEC_GPU_IO_DISABLED,
            guardStaticDetail = GUARD_STATIC_DETAIL,
            guardMotion = GUARD_MOTION,
            optV422Recommended = OPT_V422_RECOMMENDED,
            optFoldConvBeta = OPT_FOLD_CONV_BETA,
            optPruneIdentityOps = OPT_PRUNE_IDENTITY,
            callConfigureEx = { _, _, _, _ -> exCalls++; 0 },
            callConfigureLegacy = { legacyCalls++; 0 },
            callSetOptFlags = { optCalls++; 0 }
        )
        assertEquals(0, cpuResult)
        assertEquals(0, exCalls)
        assertEquals(1, legacyCalls)
        assertEquals(0, optCalls)
    }

    @Test
    fun closeWithRetirementAlwaysClosesFixtureAndPreservesPrimaryException() {
        var retireCalls = 0
        val primary = IllegalStateException("backpressure")
        val secondary = RuntimeException("fixture close failed")
        var caught: Throwable? = null
        try {
            FrameRifeConfigPolicy.closeWithRetirement(
                selected = AutoCloseable { throw primary },
                retire = AutoCloseable {
                    retireCalls++
                    throw secondary
                }
            )
        } catch (t: Throwable) {
            caught = t
        }
        assertEquals(1, retireCalls)
        assertSame(primary, caught)
        assertEquals(listOf(secondary), caught!!.suppressed.toList())
    }

    @Test
    fun qcomMotionPreloadLoadsAbsolutePathBeforeEnsureLoadedAndFallsBackWhenAbsent() {
        val calls = mutableListOf<String>()
        FrameQcomPluginFactory.loadQcomMotionWithPreload(
            preloadedPath = "/data/user/0/pkg/libmeguviz_qcom_motion.so",
            loadAbsolutePath = { path -> calls += "load:$path" },
            invokeEnsureLoaded = { calls += "ensure" }
        )
        assertEquals(listOf("load:/data/user/0/pkg/libmeguviz_qcom_motion.so", "ensure"), calls)

        calls.clear()
        val preloadErr = UnsatisfiedLinkError("preload failed")
        val ensureErr = IllegalStateException("ensure failed")
        var caught: Throwable? = null
        try {
            FrameQcomPluginFactory.loadQcomMotionWithPreload(
                preloadedPath = "/data/user/0/pkg/libmeguviz_qcom_motion.so",
                loadAbsolutePath = {
                    calls += "load"
                    throw preloadErr
                },
                invokeEnsureLoaded = {
                    calls += "ensure"
                    throw ensureErr
                }
            )
        } catch (t: Throwable) {
            caught = t
        }
        assertEquals(listOf("load", "ensure"), calls)
        assertSame(ensureErr, caught)
        assertEquals(listOf(preloadErr), caught!!.suppressed.toList())

        calls.clear()
        FrameQcomPluginFactory.loadQcomMotionWithPreload(
            preloadedPath = null,
            loadAbsolutePath = { calls += "load" },
            invokeEnsureLoaded = { calls += "ensure" }
        )
        assertEquals(listOf("ensure"), calls)
    }

    @Test
    fun forcedAhbBudgetAlignsToSingleSourcePeriodInsteadOfDeepPipelineLimit() {
        val period30 = 33_333_333L
        val period24 = 41_666_667L
        // Normal mode caps to capabilityLimitMs when tighter than 1 source period
        assertEquals(
            26_000_000L,
            FrameRifeConfigPolicy.resolveAhbProfileBudgetNs(
                periodNs = period30,
                capabilityLimitMs = 26.0,
                bypassFrameBudget = false
            )
        )
        // Normal mode still caps at 1 period even if capabilityLimitMs is higher
        assertEquals(
            period30,
            FrameRifeConfigPolicy.resolveAhbProfileBudgetNs(
                periodNs = period30,
                capabilityLimitMs = 45.0,
                bypassFrameBudget = false
            )
        )
        // Forced mode lifts capabilityLimitMs headroom, but never exceeds 1 source period (never 120ms)
        assertEquals(
            period30,
            FrameRifeConfigPolicy.resolveAhbProfileBudgetNs(
                periodNs = period30,
                capabilityLimitMs = 26.0,
                bypassFrameBudget = true
            )
        )
        assertEquals(
            period24,
            FrameRifeConfigPolicy.resolveAhbProfileBudgetNs(
                periodNs = period24,
                capabilityLimitMs = 26.0,
                bypassFrameBudget = true
            )
        )
    }
}

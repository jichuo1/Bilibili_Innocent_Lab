// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.coordinator

import com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner
import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 原生功能间协调器与插件协调器联动的源码契约护栏：
 * - `HookEntry` 将所有常规 Hook 注册收口至 `NativeHookCoordinator`，并向 `HostPluginCoordinator` 注入共享物理槽；
 * - 后台版本适配完成后同步刷新 `hostPlugins.onHostAdaptation(adapted)`；
 * - `SharedHookDispatcher` 热路径使用无锁 `@Volatile` 快照数组而非每次回调加锁拷贝列表；
 * - 首页推荐流通过 `ContentFilterPipeline.contentRevisionToken()` 失效记忆缓存，避免计数不变导致的陈旧命中。
 */
class NativeHookCoordinatorContractTest {

    @Test
    fun `native coordinator links with plugin dispatcher and keeps hot paths lock-free`() {
        val hookEntry = SourceContract.read("hook/HookEntry.kt")
        assertTrue(hookEntry.contains("val nativeHookCoordinator = NativeHookCoordinator("))
        assertTrue(hookEntry.contains("nativeHookCoordinator.install(id, method, exceptionPolicy, block = block)"))
        assertTrue(hookEntry.contains("nativeHookCoordinator.install(id, constructor, block = block)"))
        assertTrue(hookEntry.contains("pluginPhysicalInstaller = nativeHookCoordinator.asPluginPhysicalInstaller()"))
        assertTrue(hookEntry.contains("hostPlugins.onHostAdaptation(adapted)"))
        assertTrue(hookEntry.contains("RoamingCompatHook.configure(logEnabled, logVerbose, modernRuntime, nativeHookCoordinator)"))

        val dispatcher = SourceContract.read("plugin/dispatch/SharedHookDispatcher.kt")
        val beforeBody = KotlinSourceScanner.functions(dispatcher, "dispatchBefore").single()
        val afterBody = KotlinSourceScanner.functions(dispatcher, "dispatchAfter").single()
        assertFalse("dispatchBefore must read volatile snapshot without lock", beforeBody.contains("synchronized("))
        assertFalse("dispatchAfter must read volatile snapshot without lock", afterBody.contains("synchronized("))
        assertTrue(beforeBody.contains("slot.snapshot"))
        assertTrue(afterBody.contains("slot.snapshot"))

        val feed = SourceContract.read("hook/feature/HomeRecommendPurifyFeatureInstaller.kt")
        assertTrue(feed.contains("pluginPipeline?.contentRevisionToken()"))
        assertFalse(feed.contains("pluginPipeline.contentFilterCount()"))

        val wire = SourceContract.read("hook/feature/KmpGrpcWireChannel.kt")
        assertTrue(wire.contains("fun flushMirrorIfDirty()"))
        assertTrue(wire.contains("fun flushRequestIfDirty()"))
    }
}

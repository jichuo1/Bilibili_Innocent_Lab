// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.coordinator

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.RoamingCompatHook
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.FakeXposedFramework
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.HookExceptionPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.HookSubscriberKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.HookSubscriptionRequest
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.SharedHookDispatcher
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.SharedHookSubscribeResult
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import io.github.libxposed.api.XposedInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.lang.reflect.Executable

class NativeHookCoordinatorTest {

    private class HostTarget {
        fun compute(input: String, count: Int): String = "$input:$count"
        fun checkFlag(key: String, fallback: Boolean): Boolean = fallback
        fun applyModifier(modifier: String): String = modifier
        fun writePcm(data: ByteArray, offset: Int, size: Int): Int = size
    }

    private fun method(name: String, vararg paramTypes: Class<*>): Executable =
        HostTarget::class.java.getDeclaredMethod(name, *paramTypes)

    private fun chain(
        executable: Executable,
        receiver: Any?,
        initialArgs: Array<Any?>,
        proceedBlock: (Array<Any?>) -> Any?
    ): XposedInterface.Chain = object : XposedInterface.Chain {
        override fun getExecutable(): Executable = executable
        override fun getThisObject(): Any? = receiver
        override fun getArgs(): List<Any?> = initialArgs.toList()
        override fun getArg(index: Int): Any? = initialArgs[index]
        override fun proceed(): Any? = proceedBlock(initialArgs)
        override fun proceed(args: Array<Any?>): Any? = proceedBlock(args)
        override fun proceedWith(thisObject: Any): Any? = proceedBlock(initialArgs)
        override fun proceedWith(thisObject: Any, args: Array<Any?>): Any? = proceedBlock(args)
    }

    private fun newCoordinator(): Triple<FakeXposedFramework, ModernHookRuntime, NativeHookCoordinator> {
        val framework = FakeXposedFramework()
        val runtime = ModernHookRuntime(framework.xposed)
        runtime.attachHost("tv.danmaku.bili", javaClass.classLoader!!)
        val coordinator = NativeHookCoordinator(
            physicalBridge = { slotId, executable, policy, configure ->
                runtime.install(slotId, executable, policy, configure)
            },
            onFaultOwner = runtime::noteFeatureFault
        )
        return Triple(framework, runtime, coordinator)
    }

    private interface Producer<T> { fun value(): T }
    private class StringProducer : Producer<String> { override fun value() = "host" }

    @Test
    fun covariantImplementationAndBridgeKeepSeparatePhysicalOwnership() {
        val (framework, _, coordinator) = newCoordinator()
        val methods = StringProducer::class.java.declaredMethods.filter { it.name == "value" }
        val bridge = methods.single { it.isBridge }
        val implementation = methods.single { !it.isBridge }
        val handles = listOf(implementation, bridge).map { method ->
            coordinator.install("same.id", method) { after { result = method.returnType.name } }
        }
        assertEquals(2, framework.handles.size)
        handles.first().unhook()
        assertEquals(1, framework.unhooks)
        val value = framework.handles.last().hooker.intercept(chain(bridge, StringProducer(), emptyArray()) { "host" })
        assertEquals(Any::class.java.name, value)
        handles.last().unhook()
        assertEquals(2, framework.unhooks)
    }

    @Test
    fun shapeChangeBuildsBusinessConfigurationOnceAndKeepsFailedPlanPrivate() {
        val framework = FakeXposedFramework()
        val runtime = ModernHookRuntime(framework.xposed)
        var onReplace: (() -> Unit)? = null
        val coordinator = NativeHookCoordinator({ id, member, policy, configuration ->
            onReplace?.invoke()
            runtime.install(id, member, policy, configuration)
        })
        val m = method("compute", String::class.java, Int::class.javaPrimitiveType!!)
        val trace = mutableListOf<String>()
        var configurations = 0
        coordinator.install("first", m) {
            configurations++
            before { trace += "first" }
        }
        val second = coordinator.install("second", m) { before { trace += "second" } }
        onReplace = {
            // The backend can still deliver the old physical callback while preparing its replacement.
            framework.handles.single().hooker.intercept(chain(m, HostTarget(), arrayOf("v", 1)) { "host" })
            throw UnsupportedOperationException("replacement rejected")
        }
        try {
            coordinator.install("candidate", m) {
                before { trace += "uncommitted" }
                after { trace += "uncommitted.after" }
            }
            fail("replacement was rejected")
        } catch (expected: UnsupportedOperationException) {
            assertEquals("replacement rejected", expected.message)
        }
        assertEquals(listOf("first", "second"), trace)
        assertEquals(2, coordinator.diagnostics().logicalSubscriptionCount)
        onReplace = null
        second.unhook()
        assertEquals(1, configurations)
    }

    @Test
    fun coalescesMultipleNativeFeaturesIntoSinglePhysicalHookWithNestedLifoOrderAndIsolatedExtras() {
        val (framework, _, coordinator) = newCoordinator()
        val target = HostTarget()
        val m = method("compute", String::class.java, Int::class.javaPrimitiveType!!)
        val trace = mutableListOf<String>()

        coordinator.install("feature.a", m) {
            before {
                trace += "A.before(${argOrNull(0)})"
                setObjectExtra("shared_key", "from_A")
                setArg(0, "${argOrNull(0)}+A")
            }
            after {
                trace += "A.after(${getObjectExtra("shared_key")},${result})"
                result = "${result}|A"
            }
        }
        coordinator.install("feature.b", m) {
            before {
                trace += "B.before(${argOrNull(0)})"
                setObjectExtra("shared_key", "from_B")
                setArg(0, "${argOrNull(0)}+B")
            }
            after {
                trace += "B.after(${getObjectExtra("shared_key")},${result})"
                result = "${result}|B"
            }
        }

        // 两个逻辑功能合并为 1 个物理 Hook（原地 replaceHook 升级），不叠加第二层框架跳板。
        assertEquals(1, framework.handles.size)
        val diag = coordinator.diagnostics()
        assertEquals(1, diag.physicalHookCount)
        assertEquals(2, diag.logicalSubscriptionCount)
        assertEquals(1, diag.coalescedSlotCount)

        val out = framework.handles.single().hooker.intercept(
            chain(m, target, arrayOf("x", 1)) { args ->
                trace += "HOST(${args[0]})"
                "${args[0]}:${args[1]}"
            }
        )
        assertEquals("x+A+B:1|B|A", out)
        assertEquals(
            listOf(
                "A.before(x)",
                "B.before(x+A)",
                "HOST(x+A+B)",
                "B.after(from_B,x+A+B:1)",
                "A.after(from_A,x+A+B:1|B)"
            ),
            trace
        )
    }

    @Test
    fun shortCircuitInBeforeSkipsInnerSubscribersAndHostWhileUnwindingOuterAfter() {
        val (framework, _, coordinator) = newCoordinator()
        val types = requireNotNull(HookPointRegistry(javaClass.classLoader)
            .resolveParameterClasses(listOf(String::class.java.name, "boolean")))
        val m = method("checkFlag", *types)
        val trace = mutableListOf<String>()
        var hostCalled = false

        coordinator.install("outer.observer", m, priority = 50) {
            before { trace += "outer.before" }
            after { trace += "outer.after($result)" }
        }
        coordinator.install("incognito.broadcast.kmp", m) {
            before {
                trace += "incognito.before"
                if (argOrNull(0) == "grpc_broadcast_enable") result = false
            }
        }
        coordinator.install("cloud_key_freeze.kconfig.0", m) {
            after {
                trace += "freeze.after"
                result = true
            }
        }

        val result = framework.handles.single().hooker.intercept(
            chain(m, HostTarget(), arrayOf("grpc_broadcast_enable", true)) {
                hostCalled = true
                true
            }
        )
        assertEquals(false, result)
        assertFalse(hostCalled)
        assertEquals(listOf("outer.before", "incognito.before", "outer.after(false)"), trace)
    }

    @Test
    fun faultInOneNativeSubscriberIsIsolatedAndAttributedWithoutBreakingSiblings() {
        val (framework, runtime, coordinator) = newCoordinator()
        val m = method("compute", String::class.java, Int::class.javaPrimitiveType!!)
        val trace = mutableListOf<String>()

        coordinator.install("broken.feature", m) {
            faultOwner = "broken_owner"
            before {
                trace += "broken.before"
                args[1] = 90
                result = "corrupted"
                error("boom in before")
            }
            after {
                trace += "broken.after.should_not_run"
            }
        }
        coordinator.install("healthy.feature", m) {
            faultOwner = "healthy_owner"
            before {
                trace += "healthy.before"
                setArg(0, "clean")
            }
            after {
                trace += "healthy.after($result)"
                assertEquals("clean", argOrNull(0))
                result = "${result}!"
            }
        }
        coordinator.install("broken.after.feature", m) {
            faultOwner = "broken_after_owner"
            after {
                trace += "broken.after"
                setArg(0, "corrupted-after")
                result = "bad"
                error("boom in after")
            }
        }

        val out = framework.handles.single().hooker.intercept(
            chain(m, HostTarget(), arrayOf("raw", 7)) { args ->
                trace += "HOST(${args[0]})"
                "${args[0]}:${args[1]}"
            }
        )
        assertEquals("clean:7!", out)
        assertEquals(
            listOf("broken.before", "healthy.before", "HOST(clean)", "broken.after", "healthy.after(clean:7)"),
            trace
        )

        val drained = mutableListOf<String>()
        runtime.drainFaults { drained += it }
        assertEquals(setOf("broken_owner", "broken_after_owner"), drained.toSet())
    }

    @Test
    fun mineMenuFilterAndEntryInjectionShareOneSlotWithInjectionLast() {
        val (framework, _, coordinator) = newCoordinator()
        val build = method("compute", String::class.java, Int::class.javaPrimitiveType!!)
        val menu = mutableListOf("Settings", "Promotion")
        coordinator.install(
            "roaming:mine-build:${build.toGenericString()}", build,
            priority = RoamingCompatHook.MINE_ENTRY_BUILD_PRIORITY
        ) {
            after { menu += "Module settings" }
        }
        coordinator.install("mine.components.legacy.0", build) {
            after {
                assertEquals(listOf("Settings", "Promotion"), menu)
                menu.remove("Promotion")
            }
        }

        assertEquals(1, coordinator.diagnostics().physicalHookCount)
        assertEquals(2, coordinator.diagnostics().logicalSubscriptionCount)
        framework.handles.single().hooker.intercept(chain(build, HostTarget(), arrayOf("menu", 0)) { "built" })
        assertEquals(listOf("Settings", "Module settings"), menu)
    }

    @Test
    fun mineEntryClickShortCircuitsOnlyTheInjectedUri() {
        val (framework, _, coordinator) = newCoordinator()
        val click = method("applyModifier", String::class.java)
        val order = mutableListOf<String>()
        coordinator.install("plugin", click, priority = NativeHookPriority.PLUGIN_BRIDGE) {
            before { order += "plugin" }
        }
        coordinator.install("roaming:mine-click:${click.toGenericString()}", click) {
            before {
                if (argOrNull(0) != "bilibili://bilab/settings") return@before
                order += "module settings"
                result = null
            }
        }
        val hook = framework.handles.single().hooker
        fun clickUri(uri: String) = hook.intercept(chain(click, HostTarget(), arrayOf(uri)) {
            order += "host"
            "opened"
        })

        assertEquals(null, clickUri("bilibili://bilab/settings"))
        assertEquals("opened", clickUri("activity://main/preference"))
        assertEquals(listOf("module settings", "plugin", "host"), order)
    }

    @Test
    fun explicitPrioritiesCoordinateAudioTrackAndComposeSetModifier() {
        val (framework, _, coordinator) = newCoordinator()
        // 1. AudioTrack#write: FrameInterpolation (AUDIO_PIPELINE_OUTER=20) 先于 AudioRescue (0) 调整偏移/丢帧
        val audioWrite = method("writePcm", ByteArray::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
        assertEquals(NativeHookPriority.AUDIO_PIPELINE_OUTER, NativeHookPriority.resolve("player_frame_interpolation.audio.write3"))
        assertEquals(NativeHookPriority.DEFAULT_NATIVE, NativeHookPriority.resolve("audio_rescue.write.0"))
        assertTrue(NativeHookPriority.resolve("player_frame_interpolation.audio.write3") > NativeHookPriority.resolve("audio_rescue.write.0"))
        val audioOrder = mutableListOf<String>()
        coordinator.install("audio_rescue.write.0", audioWrite) {
            before { audioOrder += "rescue.before(off=${argOrNull(1)},size=${argOrNull(2)})" }
            after { audioOrder += "rescue.after($result)" }
        }
        coordinator.install("player_frame_interpolation.audio.write3", audioWrite) {
            before {
                audioOrder += "interp.before"
                setArg(1, 16)
                setArg(2, 48)
            }
            after {
                audioOrder += "interp.after($result)"
                result = (result as Int) + 16
            }
        }
        val written = framework.handles[0].hooker.intercept(
            chain(audioWrite, HostTarget(), arrayOf(ByteArray(64), 0, 64)) { args -> args[2] }
        )
        assertEquals(64, written)
        assertEquals(
            listOf("interp.before", "rescue.before(off=16,size=48)", "rescue.after(48)", "interp.after(48)"),
            audioOrder
        )

        // 2. Compose setModifier: BottomLabels/TopTabCentering (+10) 先包裹，ChromeHooks (0) 作为最外层记账
        val setModifier = method("applyModifier", String::class.java)
        var chromeAfterSawOwnModifier = false
        coordinator.install("host_chrome.compose.modifier", setModifier) {
            before {
                val decorated = "chrome(${argOrNull(0)})"
                setArg(0, decorated)
                setObjectExtra("applied", decorated)
            }
            after {
                chromeAfterSawOwnModifier = argOrNull(0) === getObjectExtra("applied")
            }
        }
        coordinator.install("host_chrome.compose.item_semantics", setModifier) {
            before {
                setArg(0, "semantics(${argOrNull(0)})")
            }
        }
        val applied = framework.handles[1].hooker.intercept(
            chain(setModifier, HostTarget(), arrayOf("base")) { args -> args[0] }
        )
        assertEquals("chrome(semantics(base))", applied)
        assertTrue(chromeAfterSawOwnModifier)
    }

    @Test
    fun deliverToHostStaysIsolatedInPassthroughSlot() {
        val (framework, _, coordinator) = newCoordinator()
        val m = method("compute", String::class.java, Int::class.javaPrimitiveType!!)

        coordinator.install("privacy.block", m, HookExceptionPolicy.DELIVER_TO_HOST) {
            before { throw IOException("blocked") }
        }
        coordinator.install("normal.observe", m, HookExceptionPolicy.PROTECT_HOST) {
            before { /* protected */ }
        }

        assertEquals(2, framework.handles.size)
        assertEquals(
            listOf(XposedInterface.ExceptionMode.PASSTHROUGH, XposedInterface.ExceptionMode.PROTECTIVE),
            framework.modes
        )
        try {
            framework.handles[0].hooker.intercept(chain(m, HostTarget(), arrayOf("a", 1)) { "ok" })
            fail("Expected IOException to propagate under DELIVER_TO_HOST")
        } catch (expected: IOException) {
            assertEquals("blocked", expected.message)
        }
    }

    @Test
    fun pluginSharedHookDispatcherSharesSinglePhysicalHookWithNativeFeaturesAndIsolatesPluginFaults() {
        val (framework, _, coordinator) = newCoordinator()
        val dispatcher = SharedHookDispatcher(coordinator.asPluginPhysicalInstaller())
        val m = method("compute", String::class.java, Int::class.javaPrimitiveType!!)
        val trace = mutableListOf<String>()
        var pluginFaults = 0

        val nativeHandle = coordinator.install("native.feed", m) {
            before {
                trace += "native.before"
                setArg(0, "native:${argOrNull(0)}")
            }
            after {
                trace += "native.after($result)"
                result = "${result}:native"
            }
        }
        val failedNative = coordinator.install("native.failed", m) {
            before {
                setArg(0, "failed-value")
                error("mutation must not reach the plugin bridge")
            }
        }

        val observeSub = dispatcher.subscribe(
            HookSubscriptionRequest(
                subscriptionId = "plugin.obs",
                ownerId = "com.example.observer",
                kind = HookSubscriberKind.PLUGIN,
                pointId = "compute",
                member = m,
                accessMode = PluginCapabilityAccessMode.OBSERVE,
                onBefore = { ctx ->
                    trace += "plugin.obs.before(${ctx.argOrNull(0)})"
                    // 观察者企图篡改参数和返回值必须被丢弃
                    ctx.setArg(0, "hacked")
                    ctx.setResult("forged")
                },
                onAfter = { ctx ->
                    trace += "plugin.obs.after(${ctx.resultOrNull()})"
                    ctx.setResult("forged_after")
                }
            )
        )
        assertTrue(observeSub is SharedHookSubscribeResult.Subscribed)

        val crashingSub = dispatcher.subscribe(
            HookSubscriptionRequest(
                subscriptionId = "plugin.crash",
                ownerId = "com.example.crash",
                kind = HookSubscriberKind.PLUGIN,
                pointId = "compute",
                member = m,
                accessMode = PluginCapabilityAccessMode.OBSERVE,
                onFault = { pluginFaults++ },
                onBefore = { error("plugin boom") }
            )
        )
        assertTrue(crashingSub is SharedHookSubscribeResult.Subscribed)

        // 1 个原生功能 + 2 个插件共享同一个底层物理 Hook！
        assertEquals(1, framework.handles.size)
        val diag = coordinator.diagnostics()
        assertEquals(1, diag.physicalHookCount)
        assertEquals(1, diag.pluginBridgedSlotCount)
        assertEquals(1, dispatcher.physicalHookCount())

        val out1 = framework.handles.single().hooker.intercept(
            chain(m, HostTarget(), arrayOf("v", 2)) { args -> "${args[0]}:${args[1]}" }
        )
        assertEquals("native:v:2:native", out1)
        assertEquals(1, pluginFaults)
        assertEquals(1, dispatcher.subscriberCount(m))
        assertEquals(
            listOf(
                "native.before",
                "plugin.obs.before(native:v)",
                "plugin.obs.after(native:v:2)",
                "native.after(native:v:2)"
            ),
            trace
        )

        // 卸载全部插件后，原生 Hook 仍保持有效，底层物理 Hook 不会被误拆。
        (observeSub as SharedHookSubscribeResult.Subscribed).handle.close()
        assertEquals(0, dispatcher.physicalHookCount())
        assertEquals(0, framework.unhooks)
        assertEquals(1, coordinator.diagnostics().physicalHookCount)
        val out2 = framework.handles.single().hooker.intercept(
            chain(m, HostTarget(), arrayOf("v2", 3)) { args -> "${args[0]}:${args[1]}" }
        )
        assertEquals("native:v2:3:native", out2)
        failedNative.unhook()

        // 原生也卸载后，物理 Hook 干净释放。
        nativeHandle.unhook()
        assertEquals(1, framework.unhooks)
        assertEquals(0, coordinator.diagnostics().physicalHookCount)
    }
}

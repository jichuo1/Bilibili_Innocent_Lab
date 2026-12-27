// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureRuntimeStage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookRegistrar
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.HookExceptionPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import io.github.jichuo1.meguviz.hook.api.ErrorPolicy
import io.github.jichuo1.meguviz.hook.api.HookId
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import io.github.jichuo1.meguviz.hook.core.HookEnvironment as MeguvizHookEnvironment
import io.github.jichuo1.meguviz.hook.testing.FakeBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

class HostPerfHookSupportTest {

    private interface MarkerInterface
    private abstract class AbstractMarker : MarkerInterface
    private class TargetSample {
        var calls: Int = 0

        fun echo(input: String): String {
            calls++
            return "orig:$input"
        }

        fun ping(): Int {
            calls++
            return 42
        }

        class ConcreteNested : MarkerInterface
        abstract class AbstractNested : MarkerInterface
        interface NestedInterface : MarkerInterface
    }

    private class FakeRegistrar(
        private val failId: String? = null
    ) : HookRegistrar, AutoCloseable {
        val backend: FakeBackend = FakeBackend.create()
        private val megEnv: MeguvizHookEnvironment = MeguvizHookEnvironment.create(backend)
        val installedExactIds = mutableListOf<String>()
        val installedCtorIds = mutableListOf<String>()

        override fun first(
            id: String,
            className: String,
            methodName: String,
            block: ModernMemberHookCreator.() -> Unit
        ) = error("Unexpected first() for $id")

        override fun all(
            id: String,
            className: String,
            methodName: String,
            block: ModernMemberHookCreator.() -> Unit
        ) = error("Unexpected all() for $id")

        override fun exact(
            id: String,
            owner: Class<*>,
            methodName: String,
            vararg parameterTypes: Class<*>,
            block: ModernMemberHookCreator.() -> Unit
        ) {
            check(id != failId) { "Simulated exact failure for $id" }
            val method = owner.getDeclaredMethod(methodName, *parameterTypes)
            val spec = ModernMemberHookCreator(method).apply(block)
                .toSpec(HookId.of(id), ErrorPolicy.PROPAGATE)
            val receipt = megEnv.install(spec)
            assertTrue(receipt.message(), receipt.isInstalled)
            installedExactIds += id
        }

        override fun adapted(
            id: String,
            point: VersionAdapter.HookPoint,
            exceptionPolicy: HookExceptionPolicy,
            block: ModernMemberHookCreator.() -> Unit
        ) = error("Unexpected adapted() for $id")

        override fun constructor(
            id: String,
            constructor: Constructor<*>,
            block: ModernMemberHookCreator.() -> Unit
        ) {
            check(id != failId) { "Simulated constructor failure for $id" }
            ModernMemberHookCreator(constructor).apply(block)
            installedCtorIds += id
        }

        override fun close() = megEnv.close()
    }

    private fun createEnv(
        registrar: FakeRegistrar,
        processName: String = HostPerfHookSupport.TARGET_MAIN_PROCESS,
        infoLogs: MutableList<Pair<String, String>> = mutableListOf(),
        errorLogs: MutableList<Pair<String, String>> = mutableListOf(),
        stages: MutableList<Pair<String, FeatureRuntimeStage>> = mutableListOf()
    ): HookEnvironment = HookEnvironment(
        processName = processName,
        classLoader = javaClass.classLoader,
        hookPoints = HookPointRegistry(javaClass.classLoader),
        registrar = registrar,
        logInfo = { k, m -> infoLogs += k to m },
        logError = { k, m -> errorLogs += k to m },
        reportStatus = { _, _ -> },
        runtimeEvidence = { id, stage, _ -> stages += id to stage }
    )

    @Test
    fun configDefaultsAreAllOffAndPerfAdapterOnlyEnabledWhenRequired() {
        val defaults = HostPerfConfig()
        assertFalse(defaults.idleRenderEnabled)
        assertFalse(defaults.chronosEnabled)
        assertFalse(defaults.lazyProcessEnabled)
        assertFalse(defaults.runtimeTrimEnabled)
        assertFalse(defaults.requiresPerfAdapter)

        assertFalse(HostPerfConfig(idleRenderEnabled = true, chronosEnabled = true).requiresPerfAdapter)
        assertTrue(HostPerfConfig(lazyProcessEnabled = true).requiresPerfAdapter)
        assertTrue(HostPerfConfig(runtimeTrimEnabled = true).requiresPerfAdapter)
    }

    @Test
    fun mainProcessCheckRejectsSubprocesses() {
        FakeRegistrar().use { registrar ->
            assertTrue(HostPerfHookSupport.isMainProcess(createEnv(registrar, "tv.danmaku.bili")))
            assertFalse(HostPerfHookSupport.isMainProcess(createEnv(registrar, "tv.danmaku.bili:web")))
            assertFalse(HostPerfHookSupport.isMainProcess(createEnv(registrar, "tv.danmaku.bili:download")))
            assertFalse(HostPerfHookSupport.isMainProcess(createEnv(registrar, "")))
        }
    }

    @Test
    fun circuitBreakerResetsBeforeTripAndStaysTrippedMonotonically() {
        val breaker = HostPerfHookSupport.CircuitBreaker(maxFailures = 3)
        assertFalse(breaker.isTripped)
        assertFalse(breaker.recordFailure())
        assertEquals(1, breaker.failures())
        breaker.recordSuccess()
        assertEquals(0, breaker.failures())

        assertFalse(breaker.recordFailure())
        assertFalse(breaker.recordFailure())
        assertTrue(breaker.recordFailure())
        assertTrue(breaker.isTripped)
        assertEquals(3, breaker.failures())

        // Once tripped, subsequent successes must not reset the breaker.
        breaker.recordSuccess()
        assertTrue(breaker.isTripped)
        assertEquals(3, breaker.failures())
    }

    @Test(expected = IllegalArgumentException::class)
    fun circuitBreakerRejectsNonPositiveThreshold() {
        HostPerfHookSupport.CircuitBreaker(maxFailures = 0)
    }

    @Test
    fun unitCoverageKeepsFailuresInDenominatorAndReportsExactInstallStates() {
        val partial = HostPerfHookSupport.UnitCoverage()
        partial.addExpected(3)
        partial.recordSuccess(2)
        partial.recordFailure(1)
        assertFalse(partial.isComplete)
        assertEquals(FeatureInstallResult.Installed(2, complete = false), partial.toInstallResult())

        val complete = HostPerfHookSupport.UnitCoverage(2)
        complete.recordSuccess(2)
        assertTrue(complete.isComplete)
        assertEquals(FeatureInstallResult.Installed(2, complete = true), complete.toInstallResult())
        assertEquals(
            FeatureInstallResult.Installed(2, complete = false),
            complete.toInstallResult(pendingAdaptation = true)
        )

        val failedOnly = HostPerfHookSupport.UnitCoverage(1)
        failedOnly.recordFailure(1)
        assertEquals(FeatureInstallResult.Skipped("registration-failed"), failedOnly.toInstallResult())

        val pending = HostPerfHookSupport.UnitCoverage()
        assertEquals(
            FeatureInstallResult.Skipped("missing-adapter-point"),
            pending.toInstallResult(pendingAdaptation = true)
        )
        assertEquals(
            FeatureInstallResult.Skipped("not-applicable-host"),
            pending.toInstallResult(pendingAdaptation = false)
        )
    }

    @Test
    fun logSanitizedErrorStripsThrowableMessageAndReportsErrorEvidence() {
        FakeRegistrar().use { registrar ->
            val errors = mutableListOf<Pair<String, String>>()
            val stages = mutableListOf<Pair<String, FeatureRuntimeStage>>()
            val env = createEnv(registrar, errorLogs = errors, stages = stages)

            HostPerfHookSupport.logSanitizedError(
                env = env,
                featureId = "host_perf_runtime_trim",
                key = "err_key",
                summary = "hook callback failed",
                throwable = IllegalStateException("uid=12345&access_key=top_secret_token")
            )

            assertEquals(1, errors.size)
            val message = errors.single().second
            assertTrue(message.contains("IllegalStateException"))
            assertFalse(message.contains("top_secret_token"))
            assertFalse(message.contains("12345"))
            assertEquals(listOf("host_perf_runtime_trim" to FeatureRuntimeStage.ERROR), stages)
        }
    }

    @Test
    fun reportOnceEmitsEvidenceAndInfoOnlyOnce() {
        FakeRegistrar().use { registrar ->
            val infos = mutableListOf<Pair<String, String>>()
            val stages = mutableListOf<Pair<String, FeatureRuntimeStage>>()
            val env = createEnv(registrar, infoLogs = infos, stages = stages)
            val flag = AtomicBoolean(false)

            assertTrue(
                HostPerfHookSupport.reportOnce(
                    flag,
                    env,
                    "host_perf_runtime_trim",
                    FeatureRuntimeStage.APPLIED,
                    "log_k",
                    "[BIL] applied"
                )
            )
            assertFalse(
                HostPerfHookSupport.reportOnce(
                    flag,
                    env,
                    "host_perf_runtime_trim",
                    FeatureRuntimeStage.APPLIED,
                    "log_k",
                    "[BIL] applied"
                )
            )
            assertEquals(1, infos.size)
            assertEquals(1, stages.size)
        }
    }

    @Test
    fun registerExactGuardedAppliesCircuitBreakerAndDowngradesAfterAccess() {
        HostThreadGuard.resetForTests()
        FakeRegistrar().use { registrar ->
            val errors = mutableListOf<Pair<String, String>>()
            val stages = mutableListOf<Pair<String, FeatureRuntimeStage>>()
            val env = createEnv(registrar, errorLogs = errors, stages = stages)
            val sample = TargetSample()
            val echoMethod: Method = TargetSample::class.java.getDeclaredMethod("echo", String::class.java)
            val pingMethod: Method = TargetSample::class.java.getDeclaredMethod("ping")

            registrar.backend.onTarget(echoMethod) { receiver, args ->
                (receiver as TargetSample).echo(args[0] as String)
            }
            registrar.backend.onTarget(pingMethod) { receiver, _ ->
                (receiver as TargetSample).ping()
            }

            // MUTABLE_ARGS with both before and after must not throw Unsupported after parameter access.
            val breaker = HostPerfHookSupport.CircuitBreaker(maxFailures = 2)
            var beforeInvocations = 0
            val okEcho = HostPerfHookSupport.registerExactGuarded(
                env = env,
                featureId = "host_perf_runtime_trim",
                hookKey = "test.echo",
                method = echoMethod,
                access = ParameterAccess.MUTABLE_ARGS,
                breaker = breaker,
                before = {
                    beforeInvocations++
                    throw IllegalArgumentException("secret_payload_must_not_leak")
                },
                after = {
                    // no-op after phase to verify READ_ARGS_VIEW downgrade
                }
            )
            assertTrue(okEcho)

            // First two invocations fail inside callback and fail-open to original method.
            assertEquals("orig:a", registrar.backend.call(echoMethod, sample, "a"))
            assertEquals("orig:b", registrar.backend.call(echoMethod, sample, "b"))
            assertTrue(breaker.isTripped)
            assertEquals(2, beforeInvocations)

            // Third invocation short-circuits the failing callback immediately and invokes original cleanly.
            assertEquals("orig:c", registrar.backend.call(echoMethod, sample, "c"))
            assertEquals(2, beforeInvocations)
            assertEquals(3, sample.calls)
            assertTrue(errors.all { !it.second.contains("secret_payload_must_not_leak") })
            assertTrue(stages.any { it.second == FeatureRuntimeStage.ERROR })

            // Zero-arg method upgrades cleanly to NO_ARGS.
            val okPing = HostPerfHookSupport.registerExactGuarded(
                env = env,
                featureId = "host_perf_runtime_trim",
                hookKey = "test.ping",
                method = pingMethod,
                access = ParameterAccess.READ_ARGS_VIEW,
                before = { result = 99 }
            )
            assertTrue(okPing)
            assertEquals(99, registrar.backend.call(pingMethod, sample))
        }
    }

    @Test
    fun registerFailuresAreCapturedWithSanitizedErrorsAndConstructorRegistrationWorks() {
        FakeRegistrar(failId = "test.fail").use { registrar ->
            val errors = mutableListOf<Pair<String, String>>()
            val stages = mutableListOf<Pair<String, FeatureRuntimeStage>>()
            val env = createEnv(registrar, errorLogs = errors, stages = stages)
            val pingMethod = TargetSample::class.java.getDeclaredMethod("ping")
            val ctor = TargetSample::class.java.getDeclaredConstructor()

            assertFalse(
                HostPerfHookSupport.registerExactGuarded(
                    env = env,
                    featureId = "host_perf_runtime_trim",
                    hookKey = "test.fail",
                    method = pingMethod,
                    before = { }
                )
            )
            assertEquals(1, errors.size)
            assertTrue(errors.single().second.contains("IllegalStateException"))
            assertEquals(listOf("host_perf_runtime_trim" to FeatureRuntimeStage.ERROR), stages)

            assertTrue(
                HostPerfHookSupport.registerConstructorGuarded(
                    env = env,
                    featureId = "host_perf_runtime_trim",
                    hookKey = "test.ctor",
                    constructor = ctor,
                    after = { }
                )
            )
            assertEquals(listOf("test.ctor"), registrar.installedCtorIds)
        }
    }

    @Test
    fun runGuardedAndResolveNestedSubtypesRespectBoundaries() {
        HostThreadGuard.resetForTests()
        FakeRegistrar().use { registrar ->
            val env = createEnv(registrar)
            val breaker = HostPerfHookSupport.CircuitBreaker(maxFailures = 1)
            assertFalse(
                HostPerfHookSupport.runGuarded(env, "host_perf_runtime_trim", "task.boom", breaker) {
                    error("hidden")
                }
            )
            assertTrue(breaker.isTripped)
            var ranAfterTrip = false
            assertFalse(
                HostPerfHookSupport.runGuarded(env, "host_perf_runtime_trim", "task.boom", breaker) {
                    ranAfterTrip = true
                }
            )
            assertFalse(ranAfterTrip)
            assertEquals(1L, HostThreadGuard.failureCounts()["task.boom"])

            val nested = HostPerfHookSupport.resolveNestedSubtypes(
                ownerClass = TargetSample::class.java,
                superType = MarkerInterface::class.java,
                includeOwner = true
            )
            assertEquals(listOf(TargetSample.ConcreteNested::class.java), nested)
            assertTrue(
                HostPerfHookSupport.resolveNestedSubtypes(
                    ownerClass = AbstractMarker::class.java,
                    superType = MarkerInterface::class.java,
                    includeOwner = true
                ).isEmpty()
            )
        }
    }
}

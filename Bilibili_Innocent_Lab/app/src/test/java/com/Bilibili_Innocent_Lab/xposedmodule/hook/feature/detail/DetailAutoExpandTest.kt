// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.detail

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.DetailAutoExpandFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerPortTestRegistrar
import kotlin.jvm.functions.Function4
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailAutoExpandTest {

    private interface FakeStateFlow<T> {
        fun getValue(): T
    }

    private interface FakeMutableStateFlow<T> : FakeStateFlow<T> {
        fun setValue(newValue: Any?)
    }

    private class FakeMutableImpl(private var current: Boolean) : FakeMutableStateFlow<Boolean> {
        override fun getValue(): Boolean = current
        override fun setValue(newValue: Any?) {
            current = newValue as Boolean
        }
    }

    private class FakeStringMutableFlow(private var current: String) : FakeMutableStateFlow<String> {
        override fun getValue(): String = current
        override fun setValue(newValue: Any?) {
            current = newValue as String
        }
    }

    private class FakeReadonlyWrapper<T>(private val delegate: FakeStateFlow<T>) : FakeStateFlow<T> by delegate

    private class FakeDoubleWrapper<T>(private val inner: FakeStateFlow<T>) : FakeStateFlow<T> by inner

    private class AmbiguousWrapper(
        private val first: FakeMutableStateFlow<Boolean>,
        private val second: FakeMutableStateFlow<Boolean>
    ) : FakeStateFlow<Boolean> by first

    private class CyclicWrapper : FakeStateFlow<Boolean> {
        var selfRef: FakeStateFlow<Boolean>? = null
        override fun getValue(): Boolean = false
    }

    private class FakeRunningUiComponent
    private class FakeHeadlineData

    private class FakeTheseusHeadlineService {
        fun a(headline: String): FakeRunningUiComponent = FakeRunningUiComponent()
        fun b(intro: Int): FakeRunningUiComponent = FakeRunningUiComponent()
        fun helper(x: String, y: String): FakeRunningUiComponent = FakeRunningUiComponent()
        companion object {
            @JvmStatic
            fun staticCreate(x: String): FakeRunningUiComponent = FakeRunningUiComponent()
        }
    }

    private class FakeTheseus2Service {
        private var expandedState: Boolean = false
        fun isExpanded(): Boolean = expandedState
        fun a(scope: CoroutineScope, data: FakeHeadlineData): Any = Unit
        fun wrongFirstArg(other: String, data: FakeHeadlineData): Any = Unit
        fun b(url: String) = Unit
        fun e(value: Boolean) {
            expandedState = value
        }
        fun d(tag: String, pressed: Boolean) = Unit
    }

    private class AmbiguousTheseus2Service {
        fun e(value: Boolean) = Unit
        fun f(value: Boolean) = Unit
    }

    private class FakeFlowZipOwner {
        companion object {
            @JvmStatic
            fun combine(
                f1: FakeStateFlow<*>,
                f2: FakeStateFlow<*>,
                f3: FakeStateFlow<*>,
                transform: Function4<Any?, Any?, Any?, Any?, Any?>
            ): FakeStateFlow<*> = f1
        }
    }

    @Test
    fun `theseus creator resolver finds both single-arg RunningUIComponent factories`() {
        val methods = DetailAutoExpandPolicy.resolveTheseusCreateMethods(
            FakeTheseusHeadlineService::class.java,
            FakeRunningUiComponent::class.java
        )
        assertEquals(listOf("a", "b"), methods.map { it.name })
    }

    @Test
    fun `theseus2 resolvers require CoroutineScope first arg and unique setExpanded`() {
        val create = DetailAutoExpandPolicy.resolveTheseus2CreateHeadlineMethod(
            FakeTheseus2Service::class.java,
            FakeHeadlineData::class.java
        )
        assertNotNull(create)
        assertEquals("a", create!!.name)

        val setExpanded = DetailAutoExpandPolicy.resolveTheseus2SetExpandedMethod(
            FakeTheseus2Service::class.java
        )
        assertNotNull(setExpanded)
        assertEquals("e", setExpanded!!.name)

        val service = FakeTheseus2Service()
        setExpanded.invoke(service, true)
        assertEquals(true, service.isExpanded())

        assertNull(
            DetailAutoExpandPolicy.resolveTheseus2SetExpandedMethod(AmbiguousTheseus2Service::class.java)
        )
    }

    @Test
    fun `unwrapMutableStateFlow validates Boolean value and rejects non-Boolean ambiguous or cyclic flows`() {
        val mutable = FakeMutableImpl(false)
        assertSame(
            mutable,
            DetailAutoExpandPolicy.unwrapMutableStateFlow(
                mutable,
                FakeMutableStateFlow::class.java,
                FakeStateFlow::class.java
            )
        )

        val readonly = FakeReadonlyWrapper(mutable)
        assertSame(
            mutable,
            DetailAutoExpandPolicy.unwrapMutableStateFlow(
                readonly,
                FakeMutableStateFlow::class.java,
                FakeStateFlow::class.java
            )
        )

        val nested = FakeDoubleWrapper(readonly)
        assertSame(
            mutable,
            DetailAutoExpandPolicy.unwrapMutableStateFlow(
                nested,
                FakeMutableStateFlow::class.java,
                FakeStateFlow::class.java
            )
        )

        // Non-Boolean MutableStateFlow<String> MUST be rejected to prevent ClassCastException on setValue(true)
        val stringFlow = FakeStringMutableFlow("title")
        assertNull(
            DetailAutoExpandPolicy.unwrapMutableStateFlow(
                FakeReadonlyWrapper(stringFlow),
                FakeMutableStateFlow::class.java,
                FakeStateFlow::class.java
            )
        )

        val setValue = DetailAutoExpandPolicy.resolveMutableStateFlowSetValue(FakeMutableStateFlow::class.java)
        assertNotNull(setValue)
        setValue!!.invoke(mutable, true)
        assertEquals(true, mutable.getValue())

        val ambiguous = AmbiguousWrapper(FakeMutableImpl(false), FakeMutableImpl(false))
        assertNull(
            DetailAutoExpandPolicy.unwrapMutableStateFlow(
                ambiguous,
                FakeMutableStateFlow::class.java,
                FakeStateFlow::class.java
            )
        )

        val cyclic = CyclicWrapper().also { it.selfRef = it }
        assertNull(
            DetailAutoExpandPolicy.unwrapMutableStateFlow(
                cyclic,
                FakeMutableStateFlow::class.java,
                FakeStateFlow::class.java
            )
        )
    }

    @Test
    fun `resolveFlowCombineOwner falls back to FlowKt__ZipKt when FlowKt facade is absent`() {
        val zipOnlyLoader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> = when (name) {
                DetailAutoExpandPolicy.FLOW_KT_CLASS -> throw ClassNotFoundException(name)
                DetailAutoExpandPolicy.FLOW_KT_ZIP_CLASS -> FakeFlowZipOwner::class.java
                else -> super.loadClass(name, resolve)
            }
        }
        val owner = DetailAutoExpandPolicy.resolveFlowCombineOwner(
            zipOnlyLoader,
            FakeStateFlow::class.java,
            Function4::class.java
        )
        assertSame(FakeFlowZipOwner::class.java, owner)
    }

    @Test
    fun `installer reports skipped with ready false on missing loader and keeps theseus in denominator`() {
        val status = mutableMapOf<String, String>()
        val cov = mutableListOf<Pair<String, FeatureInstallResult>>()
        val emptyLoader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> =
                if (name.startsWith("com.bilibili.")) throw ClassNotFoundException(name)
                else super.loadClass(name, resolve)
        }
        val env = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = emptyLoader,
            hookPoints = HookPointRegistry(emptyLoader),
            registrar = PlayerPortTestRegistrar(),
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { k, v -> status[k] = v },
            capabilityEvidence = { id, res -> cov += id to res }
        )
        val res = DetailAutoExpandFeatureInstaller(enabled = true).install(env)
        assertTrue(res is FeatureInstallResult.Skipped)
        assertEquals("missing-targets", status["detail_auto_expand_status"])
        assertTrue(cov.single().second is FeatureInstallResult.Skipped)
    }
}

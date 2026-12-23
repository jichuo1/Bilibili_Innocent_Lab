// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.detail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DetailAutoExpandTest {

    private interface FakeStateFlow<T> {
        val value: T
    }

    private interface FakeMutableStateFlow<T> : FakeStateFlow<T> {
        override var value: T
        fun setValue(newValue: Any?)
    }

    private class FakeMutableImpl(initial: Boolean) : FakeMutableStateFlow<Boolean> {
        override var value: Boolean = initial
        override fun setValue(newValue: Any?) {
            value = newValue as Boolean
        }
    }

    private class FakeReadonlyWrapper(private val delegate: FakeStateFlow<Boolean>) : FakeStateFlow<Boolean> by delegate

    private class FakeDoubleWrapper(private val inner: FakeStateFlow<Boolean>) : FakeStateFlow<Boolean> by inner

    private class AmbiguousWrapper(
        private val first: FakeMutableStateFlow<Boolean>,
        private val second: FakeMutableStateFlow<Boolean>
    ) : FakeStateFlow<Boolean> by first

    private class CyclicWrapper : FakeStateFlow<Boolean> {
        var selfRef: FakeStateFlow<Boolean>? = null
        override val value: Boolean = false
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
        var expanded: Boolean = false
        fun a(scope: Any, data: FakeHeadlineData): Any = Unit
        fun b(url: String) = Unit
        fun e(value: Boolean) {
            expanded = value
        }
        fun d(tag: String, pressed: Boolean) = Unit
    }

    private class AmbiguousTheseus2Service {
        fun e(value: Boolean) = Unit
        fun f(value: Boolean) = Unit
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
    fun `theseus2 resolvers locate unique createHeadlineUi and setExpanded methods`() {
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
        assertEquals(true, service.expanded)

        assertNull(
            DetailAutoExpandPolicy.resolveTheseus2SetExpandedMethod(AmbiguousTheseus2Service::class.java)
        )
    }

    @Test
    fun `unwrapMutableStateFlow handles direct wrapped double-wrapped cyclic and ambiguous flows`() {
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

        val setValue = DetailAutoExpandPolicy.resolveMutableStateFlowSetValue(FakeMutableStateFlow::class.java)
        assertNotNull(setValue)
        setValue!!.invoke(mutable, true)
        assertEquals(true, mutable.value)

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
}

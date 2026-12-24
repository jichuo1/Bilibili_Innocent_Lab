// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.insight

import android.content.Context
import android.view.View
import android.view.ViewGroup
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import kotlin.coroutines.Continuation

/** 8.89.0+ 命名协议：bindToView 与三个重用键。 */
interface NamedComponentFixture {
    fun createViewEntry(context: Context, parent: ViewGroup): NamedEntryFixture
    fun bindToView(entry: NamedEntryFixture, continuation: Continuation<*>): Any?
    fun viewReusingKey(): Any
    fun identityEqualityKey(): Any
    fun contentEqualityKey(): Any
}
interface NamedEntryFixture { fun getRoot(): View }

/** 8.84.0–8.88.0 混淆协议：接口与 entry 名称被混淆、bindToView 变为 a，其余成员保留。 */
interface ObfuscatedComponentFixture {
    fun createViewEntry(context: Context, parent: ViewGroup): ObfuscatedEntryFixture
    fun a(entry: ObfuscatedEntryFixture, continuation: Continuation<*>): Any?
    fun viewReusingKey(): Any
    fun identityEqualityKey(): Any
    fun contentEqualityKey(): Any
}
interface ObfuscatedEntryFixture { fun getRoot(): View }
interface UnrelatedMarkerFixture { fun mark(): Int }
abstract class ObfuscatedAnchorFixture : UnrelatedMarkerFixture, ObfuscatedComponentFixture

/** 宿主若再加入抽象成员，Proxy 会把调用交给处理器；必须在安装期拒绝。 */
interface ExtendedComponentFixture {
    fun createViewEntry(context: Context, parent: ViewGroup): NamedEntryFixture
    fun bindToView(entry: NamedEntryFixture, continuation: Continuation<*>): Any?
    fun viewReusingKey(): Any
    fun identityEqualityKey(): Any
    fun contentEqualityKey(): Any
    fun onRecycled(entry: NamedEntryFixture)
}
interface ExtendedEntryFixture { fun getRoot(): View; fun binding(): Any }
interface ExtendedEntryComponentFixture {
    fun createViewEntry(context: Context, parent: ViewGroup): ExtendedEntryFixture
    fun bindToView(entry: ExtendedEntryFixture, continuation: Continuation<*>): Any?
    fun viewReusingKey(): Any
    fun identityEqualityKey(): Any
    fun contentEqualityKey(): Any
}

interface InsightComponentFixture {
    fun viewReusingKey(): Any
    fun identityEqualityKey(): Any
    fun contentEqualityKey(): Any
}
interface InsightEntryFixture { fun getRoot(): View }

open class FakeRecyclerFixture
class FakeUnitedRecyclerFixture : FakeRecyclerFixture()

class RunningComponentV9Fixture(
    val component: NamedComponentFixture,
    val spanSize: Int,
    val stateDriver: ((Continuation<*>) -> Any?)?
)

class RunningComponentV884Fixture(
    val component: ObfuscatedComponentFixture,
    val stateDriver: ((Continuation<*>) -> Any?)?
)

/** 模拟 9.25 IntroRecycleViewService：bind(UnitedRecyclerView, Continuation) 与 insert(int, List)，adapter 持有活视图。 */
class IntroServiceV925Fixture(initial: List<RunningComponentV9Fixture>) {
    val backing: MutableList<RunningComponentV9Fixture> = initial.toMutableList()
    val liveAdapterView: List<NamedComponentFixture> = object : AbstractList<NamedComponentFixture>(), RandomAccess {
        override val size: Int get() = backing.size
        override fun get(index: Int): NamedComponentFixture = backing[index].component
    }
    fun b(recycler: FakeUnitedRecyclerFixture, continuation: Continuation<*>): Any = Unit
    fun f(index: Int, items: List<RunningComponentV9Fixture>) {
        backing.addAll(index.coerceIn(0, backing.size), items)
    }
    companion object {
        @JvmStatic fun staticHelper(index: Int, items: List<RunningComponentV9Fixture>) = Unit
    }
}

/** 模拟 8.90.2 IntroRecycleViewService：bind(UnitedRecyclerView, Continuation) 与 insert(List, int)。 */
class IntroServiceV890Fixture {
    val backing: MutableList<RunningComponentV9Fixture> = mutableListOf()
    fun q(recycler: FakeUnitedRecyclerFixture, continuation: Continuation<*>): Any = Unit
    fun v(items: List<RunningComponentV9Fixture>, index: Int) {
        backing.addAll(index.coerceIn(0, backing.size), items)
    }
}

/** 模拟 8.84.0 IntroRecycleViewService：单参 bind(UnitedRecyclerView)、insert(List, int) 与两参 RunningUIComponent。 */
class IntroServiceV884Fixture {
    val backing: MutableList<RunningComponentV884Fixture> = mutableListOf()
    fun k(recycler: FakeUnitedRecyclerFixture) = Unit
    fun o(items: List<RunningComponentV884Fixture>, index: Int) {
        backing.addAll(index.coerceIn(0, backing.size), items)
    }
}

class AmbiguousIntroServiceFixture {
    fun b(recycler: FakeUnitedRecyclerFixture, continuation: Continuation<*>): Any = Unit
    fun firstInsert(index: Int, items: List<Any>) = Unit
    fun secondInsert(items: List<Any>, index: Int) = Unit
}

class InsightUiComponentsTest {
    private val loader = javaClass.classLoader!!
    private val continuation = Continuation::class.java
    private fun name(type: Class<*>) = type.name

    class Legacy {
        private var data: List<Any> = listOf("old")
        private val unrelated = listOf("cache")
        fun getItems(): List<Any> = data
        fun replace(items: List<Any>) { data = items }
    }
    class Current {
        @JvmField var d: List<Any> = listOf("current")
        fun updateData(items: List<Any>) { d = items }
    }
    class Ambiguous {
        @JvmField var first: List<Any> = emptyList()
        @JvmField var second: List<Any> = emptyList()
        fun updateData(items: List<Any>) { first = items }
    }
    class StaticOnly {
        companion object { @JvmField var data: List<Any> = emptyList() }
        fun updateData(items: List<Any>) = Unit
    }
    class MultipleWriters {
        @JvmField var data: List<Any> = emptyList()
        fun first(items: List<Any>) { data = items }
        fun second(items: List<Any>) { data = items }
    }

    private fun header() = InsightHeaderComponent(
        InsightComponentFixture::class.java, InsightEntryFixture::class.java,
        Unit, { error("No Android view needed for the component contract") }, bind = {}
    ).value

    private object NoopContinuation : Continuation<Any?> {
        override val context = kotlin.coroutines.EmptyCoroutineContext
        override fun resumeWith(result: Result<Any?>) = Unit
    }

    @Test
    fun verifyAdapterItemsAndHeaderComponent() {
        // legacy getter wins over unrelated list fields
        run {
            val value = Legacy()
            val plan = checkNotNull(InsightAdapterItems.resolve(value.javaClass))
            assertEquals("method", plan.readKind)
            assertEquals(listOf("old"), plan.read(value))
            plan.write.invoke(value, listOf("header", "old"))
            assertEquals(listOf("header", "old"), plan.read(value))
        }

        // current native adapter reads its unique list field and writes through updateData
        run {
            val value = Current()
            val plan = checkNotNull(InsightAdapterItems.resolve(value.javaClass))
            assertEquals("field", plan.readKind)
            assertEquals(listOf("current"), plan.read(value))
            plan.write.invoke(value, listOf("header", "current"))
            assertEquals(listOf("header", "current"), value.d)
        }

        // ambiguous list fields static fields and overloaded update plans are rejected
        run {
            assertNull(InsightAdapterItems.resolve(Ambiguous::class.java))
            assertNull(InsightAdapterItems.resolve(StaticOnly::class.java))
            assertNull(InsightAdapterItems.resolve(MultipleWriters::class.java))
        }

        // native adapter updates preserve every original item and insert exactly one module header
        run {
            val first = Any(); val second = Any(); val older = header(); val current = header()
            val original = listOf(first, older, second)
            val updated = InsightHeaderComponent.prepend(original, current)
            assertEquals(3, updated.size)
            assertSame(current, updated[0]); assertSame(first, updated[1]); assertSame(second, updated[2])
            assertSame(older, original[1])
            assertEquals(updated, InsightHeaderComponent.prepend(updated, current))
        }

        // process cached component keys contain stable values rather than views or owners
        run {
            val first = header() as InsightComponentFixture
            val second = header() as InsightComponentFixture
            assertEquals(InsightHeaderComponent.KEY, first.viewReusingKey())
            assertEquals(first.viewReusingKey(), second.viewReusingKey())
            assertEquals(InsightHeaderComponent.KEY, first.identityEqualityKey())
            assertEquals(InsightHeaderComponent.KEY, first.contentEqualityKey())
            assertNotEquals(first, second)
            assertTrue(first == first)
        }
    }

    @Test
    fun verifyComponentContractResolution() {
        // named host protocol resolves with bindToView
        run {
            val contract = checkNotNull(InsightComponentContract.resolve(loader, continuation, name(NamedComponentFixture::class.java), emptyList()))
            assertSame(NamedComponentFixture::class.java, contract.component)
            assertSame(NamedEntryFixture::class.java, contract.entry)
            assertEquals("bindToView", contract.bind.name)
        }

        // obfuscated legacy protocol is found structurally from an unobfuscated anchor
        run {
            val contract = checkNotNull(InsightComponentContract.resolve(
                loader, continuation, "missing.UIComponent",
                listOf("missing.Anchor", name(ObfuscatedAnchorFixture::class.java))
            ))
            assertSame(ObfuscatedComponentFixture::class.java, contract.component)
            assertSame(ObfuscatedEntryFixture::class.java, contract.entry)
            assertEquals("a", contract.bind.name)
        }

        // unknown abstract members on component or entry are rejected instead of failing at runtime
        run {
            assertNull(InsightComponentContract.verify(ExtendedComponentFixture::class.java, continuation))
            assertNull(InsightComponentContract.verify(ExtendedEntryComponentFixture::class.java, continuation))
            assertNull(InsightComponentContract.verify(UnrelatedMarkerFixture::class.java, continuation))
            assertNull(InsightComponentContract.resolve(loader, continuation, "missing.UIComponent", listOf("missing.Anchor")))
        }

        // obfuscated bind method reaches the bind branch of the module header
        run {
            val contract = checkNotNull(InsightComponentContract.verify(ObfuscatedComponentFixture::class.java, continuation))
            val header = InsightHeaderComponent(
                contract.component, contract.entry, Unit,
                root = { error("No Android view needed") }, bindName = contract.bind.name, bind = {}
            ).value as ObfuscatedComponentFixture
            assertEquals(InsightHeaderComponent.KEY, header.viewReusingKey())
            val entry = Proxy.newProxyInstance(loader, arrayOf(ObfuscatedEntryFixture::class.java)) { _, _, _ -> null }
                as ObfuscatedEntryFixture
            val failure = assertThrows(IllegalStateException::class.java) { header.a(entry, NoopContinuation) }
            assertEquals("invalid-insight-entry", failure.message)
        }
    }

    @Test
    fun prependedListStaysLiveWhenHostAppendsRelates() {
        val backing = mutableListOf<Any>("up", "title", "actions")
        val firstHeader = header()
        val live = InsightHeaderComponent.prepend(backing, firstHeader)
        assertTrue(live is InsightHeaderComponent.PrependedList)
        assertEquals(listOf(firstHeader, "up", "title", "actions"), live)

        // 模拟 IntroRecycleViewService 异步加载相关推荐后直接向底层可变列表 addAll
        backing.addAll(listOf("relate-1", "relate-2"))
        assertEquals(6, live.size)
        assertSame(firstHeader, live[0])
        assertEquals("relate-1", live[4])
        assertEquals("relate-2", live[5])

        // 重复前置或替换头部时解包底层列表，不嵌套也不丢失活绑定
        assertSame(live, InsightHeaderComponent.prepend(live, firstHeader))
        val replacement = header()
        val swapped = InsightHeaderComponent.prepend(live, replacement)
        backing.add("relate-3")
        assertEquals(7, swapped.size)
        assertSame(replacement, swapped[0])
        assertEquals("relate-3", swapped[6])
    }

    @Test
    fun resolveIntroServicePlanAcrossHostVersions() {
        val namedContract = checkNotNull(
            InsightComponentContract.resolve(loader, continuation, name(NamedComponentFixture::class.java), emptyList())
        )
        val headerProxy = InsightHeaderComponent(
            namedContract.component, namedContract.entry, Unit,
            root = { error("No Android view needed") }, bindName = namedContract.bind.name, bind = {}
        ).value as NamedComponentFixture
        val existingItem = Proxy.newProxyInstance(loader, arrayOf(NamedComponentFixture::class.java)) { _, _, _ -> null }
            as NamedComponentFixture
        val relateItem = Proxy.newProxyInstance(loader, arrayOf(NamedComponentFixture::class.java)) { _, _, _ -> null }
            as NamedComponentFixture

        // 9.25: (UnitedRecyclerView, Continuation) + insert(int, List) + 3-arg RunningUIComponent
        run {
            val plan = checkNotNull(
                InsightIntroServicePlan.resolve(
                    loader = loader,
                    recycler = FakeRecyclerFixture::class.java,
                    continuation = continuation,
                    component = namedContract.component,
                    serviceName = name(IntroServiceV925Fixture::class.java),
                    runningName = name(RunningComponentV9Fixture::class.java)
                )
            )
            assertEquals("b", plan.bindMethod.name)
            val service = IntroServiceV925Fixture(listOf(RunningComponentV9Fixture(existingItem, 2, null)))
            val running = plan.createRunning(headerProxy) as RunningComponentV9Fixture
            assertSame(headerProxy, running.component)
            assertEquals(2, running.spanSize)
            assertNull(running.stateDriver)
            plan.insertAt(service, 0, running)
            assertEquals(2, service.liveAdapterView.size)
            assertSame(headerProxy, service.liveAdapterView[0])
            assertSame(existingItem, service.liveAdapterView[1])

            // 模拟异步到达的相关推荐插入到末尾：adapter 活视图立即看到全部推荐
            service.f(service.backing.size, listOf(RunningComponentV9Fixture(relateItem, 1, null)))
            assertEquals(3, service.liveAdapterView.size)
            assertSame(relateItem, service.liveAdapterView[2])
        }

        // 8.90.2: (UnitedRecyclerView, Continuation) + insert(List, int) + 3-arg RunningUIComponent
        run {
            val plan = checkNotNull(
                InsightIntroServicePlan.resolve(
                    loader = loader,
                    recycler = FakeRecyclerFixture::class.java,
                    continuation = continuation,
                    component = namedContract.component,
                    serviceName = name(IntroServiceV890Fixture::class.java),
                    runningName = name(RunningComponentV9Fixture::class.java)
                )
            )
            assertEquals("q", plan.bindMethod.name)
            val service = IntroServiceV890Fixture()
            plan.insertAt(service, 0, plan.createRunning(headerProxy))
            assertEquals(1, service.backing.size)
            assertSame(headerProxy, service.backing[0].component)
            assertEquals(2, service.backing[0].spanSize)
        }

        // 8.84.0: (UnitedRecyclerView) + insert(List, int) + 2-arg RunningUIComponent + obfuscated UIComponent
        run {
            val legacyContract = checkNotNull(
                InsightComponentContract.verify(ObfuscatedComponentFixture::class.java, continuation)
            )
            val legacyHeader = InsightHeaderComponent(
                legacyContract.component, legacyContract.entry, Unit,
                root = { error("No Android view needed") }, bindName = legacyContract.bind.name, bind = {}
            ).value as ObfuscatedComponentFixture
            val plan = checkNotNull(
                InsightIntroServicePlan.resolve(
                    loader = loader,
                    recycler = FakeRecyclerFixture::class.java,
                    continuation = continuation,
                    component = legacyContract.component,
                    serviceName = name(IntroServiceV884Fixture::class.java),
                    runningName = name(RunningComponentV884Fixture::class.java)
                )
            )
            assertEquals("k", plan.bindMethod.name)
            val service = IntroServiceV884Fixture()
            plan.insertAt(service, 0, plan.createRunning(legacyHeader))
            assertEquals(1, service.backing.size)
            assertSame(legacyHeader, service.backing[0].component)
            assertNull(service.backing[0].stateDriver)
        }

        // 歧义 insert 方法拒绝安装原生路径，回退到 adapter 活视图
        assertNull(
            InsightIntroServicePlan.resolve(
                loader = loader,
                recycler = FakeRecyclerFixture::class.java,
                continuation = continuation,
                component = namedContract.component,
                serviceName = name(AmbiguousIntroServiceFixture::class.java),
                runningName = name(RunningComponentV9Fixture::class.java)
            )
        )
    }
}

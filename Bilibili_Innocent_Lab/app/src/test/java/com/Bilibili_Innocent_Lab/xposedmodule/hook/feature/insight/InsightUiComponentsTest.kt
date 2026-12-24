// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.insight

import android.content.Context
import android.view.View
import android.view.ViewGroup
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerPortTestRegistrar
import org.junit.Assert.*
import org.junit.Test
import sun.misc.Unsafe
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

class WrongGenericInsertServiceFixture {
    fun b(recycler: FakeUnitedRecyclerFixture, continuation: Continuation<*>): Any = Unit
    fun f(index: Int, tags: List<String>) = Unit
}

class NonVoidSingleArgBindServiceFixture {
    fun getAdapter(recycler: FakeUnitedRecyclerFixture): Any = Unit
    fun f(index: Int, items: List<RunningComponentV9Fixture>) = Unit
}

class ContravariantWildcardInsertServiceFixture {
    fun b(recycler: FakeUnitedRecyclerFixture, continuation: Continuation<*>): Any = Unit
    fun f(index: Int, items: MutableList<in String>) = Unit
}

class FakeGridLayoutManagerFixture(private val span: Int) {
    fun getSpanCount(): Int = span
}

@Suppress("unused", "UNUSED_PARAMETER")
class FakeAdapterListUpdateCallbackFixture {
    fun onInserted(position: Int, count: Int) = Unit
    fun onRemoved(position: Int, count: Int) = Unit
    fun onMoved(fromPosition: Int, toPosition: Int) = Unit
    fun onChanged(position: Int, count: Int, payload: Any?) = Unit
}

@Suppress("unused", "UNUSED_PARAMETER")
open class FakeRecyclerAdapterFixture {
    @JvmField var items: List<Any?> = emptyList()
    fun updateData(newItems: List<Any?>) { items = newItems }
    fun notifyItemInserted(position: Int) = Unit
    fun notifyItemRangeInserted(positionStart: Int, itemCount: Int) = Unit
    fun notifyItemRemoved(position: Int) = Unit
    fun notifyItemRangeRemoved(positionStart: Int, itemCount: Int) = Unit
    fun notifyItemChanged(position: Int) = Unit
    fun notifyItemChanged(position: Int, payload: Any?) = Unit
    fun notifyItemRangeChanged(positionStart: Int, itemCount: Int) = Unit
    fun notifyItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) = Unit
    fun notifyItemMoved(fromPosition: Int, toPosition: Int) = Unit
}

@Suppress("unused", "UNUSED_PARAMETER")
open class FakeRecyclerViewGroupFixture : ViewGroup(null) {
    var fakeAdapter: FakeRecyclerAdapterFixture? = null
    var fakeLayoutManager: Any? = null
    var postedActions: MutableList<Runnable> = mutableListOf()
    var scrolledTo: Int = -1
    fun getAdapter(): FakeRecyclerAdapterFixture? = fakeAdapter
    fun setAdapter(adapter: FakeRecyclerAdapterFixture?) { fakeAdapter = adapter }
    fun getLayoutManager(): Any? = fakeLayoutManager
    fun scrollToPosition(pos: Int) { scrolledTo = pos }
    override fun addOnAttachStateChangeListener(listener: OnAttachStateChangeListener?) = Unit
    override fun removeOnAttachStateChangeListener(listener: OnAttachStateChangeListener?) = Unit
    override fun canScrollVertically(direction: Int): Boolean = false
    override fun post(action: Runnable?): Boolean {
        if (action != null) postedActions += action
        return true
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
}

class IntroServiceViewGroupFixture(
    initial: List<RunningComponentV9Fixture>,
    private val onInsertHook: ((List<NamedComponentFixture>) -> Unit)? = null
) {
    val backing: MutableList<RunningComponentV9Fixture> = initial.toMutableList()
    val liveAdapterView: List<NamedComponentFixture> = object : AbstractList<NamedComponentFixture>(), RandomAccess {
        override val size: Int get() = backing.size
        override fun get(index: Int): NamedComponentFixture = backing[index].component
    }
    fun b(recycler: FakeRecyclerViewGroupFixture, continuation: Continuation<*>): Any = Unit
    fun f(index: Int, items: List<RunningComponentV9Fixture>) {
        backing.addAll(index.coerceIn(0, backing.size), items)
        onInsertHook?.invoke(liveAdapterView)
    }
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

        // 泛型不匹配 (List<String>) 与单参非 void bind (getAdapter) 均必须拒绝
        assertNull(
            InsightIntroServicePlan.resolve(
                loader = loader,
                recycler = FakeRecyclerFixture::class.java,
                continuation = continuation,
                component = namedContract.component,
                serviceName = name(WrongGenericInsertServiceFixture::class.java),
                runningName = name(RunningComponentV9Fixture::class.java)
            )
        )
        assertNull(
            InsightIntroServicePlan.resolve(
                loader = loader,
                recycler = FakeRecyclerFixture::class.java,
                continuation = continuation,
                component = namedContract.component,
                serviceName = name(NonVoidSingleArgBindServiceFixture::class.java),
                runningName = name(RunningComponentV9Fixture::class.java)
            )
        )
        assertNull(
            InsightIntroServicePlan.resolve(
                loader = loader,
                recycler = FakeRecyclerFixture::class.java,
                continuation = continuation,
                component = namedContract.component,
                serviceName = name(ContravariantWildcardInsertServiceFixture::class.java),
                runningName = name(RunningComponentV9Fixture::class.java)
            )
        )

        // 动态 spanSize：支持 1 列 / 3 列平板，非法值钳位 >= 1
        val dynamicPlan = checkNotNull(
            InsightIntroServicePlan.resolve(
                loader = loader,
                recycler = FakeRecyclerFixture::class.java,
                continuation = continuation,
                component = namedContract.component,
                serviceName = name(IntroServiceV925Fixture::class.java),
                runningName = name(RunningComponentV9Fixture::class.java)
            )
        )
        assertEquals(1, (dynamicPlan.createRunning(headerProxy, spanSize = 1) as RunningComponentV9Fixture).spanSize)
        assertEquals(3, (dynamicPlan.createRunning(headerProxy, spanSize = 3) as RunningComponentV9Fixture).spanSize)
        assertEquals(1, (dynamicPlan.createRunning(headerProxy, spanSize = 0) as RunningComponentV9Fixture).spanSize)
    }

    private fun <T> allocateStub(cls: Class<T>): T {
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe
        @Suppress("UNCHECKED_CAST")
        return unsafe.allocateInstance(cls) as T
    }

    private fun newStubRecycler(spanCount: Int?): FakeRecyclerViewGroupFixture =
        allocateStub(FakeRecyclerViewGroupFixture::class.java).apply {
            postedActions = mutableListOf()
            scrolledTo = -1
            fakeLayoutManager = spanCount?.let(::FakeGridLayoutManagerFixture)
        }

    private fun newHeaders(
        registrar: PlayerPortTestRegistrar,
        contract: InsightComponentContract,
        servicePlan: InsightIntroServicePlan?
    ): InsightIntroHeaders {
        val env = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = loader,
            hookPoints = HookPointRegistry(loader),
            registrar = registrar,
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { _, _ -> }
        )
        return InsightIntroHeaders(
            environment = env,
            recycler = FakeRecyclerViewGroupFixture::class.java,
            adapterType = FakeRecyclerAdapterFixture::class.java,
            getAdapter = FakeRecyclerViewGroupFixture::class.java.getMethod("getAdapter"),
            getLayoutManager = FakeRecyclerViewGroupFixture::class.java.getMethod("getLayoutManager"),
            gridLayoutManagerClass = FakeGridLayoutManagerFixture::class.java,
            getSpanCount = FakeGridLayoutManagerFixture::class.java.getMethod("getSpanCount"),
            adapterListUpdateCallbackClass = FakeAdapterListUpdateCallbackFixture::class.java,
            contract = contract,
            unit = Unit,
            scrollTo = FakeRecyclerViewGroupFixture::class.java.getMethod("scrollToPosition", Int::class.javaPrimitiveType!!),
            servicePlan = servicePlan
        )
    }

    @Test
    fun nativeIntroServiceHandlesDynamicSpanReverseOrderAndDualCardUnwrap() {
        val contract = checkNotNull(
            InsightComponentContract.resolve(loader, continuation, name(NamedComponentFixture::class.java), emptyList())
        )
        val servicePlan = checkNotNull(
            InsightIntroServicePlan.resolve(
                loader = loader,
                recycler = FakeRecyclerViewGroupFixture::class.java,
                continuation = continuation,
                component = contract.component,
                serviceName = name(IntroServiceViewGroupFixture::class.java),
                runningName = name(RunningComponentV9Fixture::class.java)
            )
        )
        val existingItem = Proxy.newProxyInstance(loader, arrayOf(NamedComponentFixture::class.java)) { _, _, _ -> null }
            as NamedComponentFixture
        val card = allocateStub(InsightCard::class.java)

        // 场景 A：service.bind 先于 attachList 到达，且 1 列 GridLayoutManager -> 原生插入 spanSize=1 且 0 个全局 notify 钩子
        run {
            val registrar = PlayerPortTestRegistrar()
            val headers = newHeaders(registrar, contract, servicePlan)
            assertEquals(2, headers.install())
            val list = newStubRecycler(spanCount = 1)
            val service = IntroServiceViewGroupFixture(listOf(RunningComponentV9Fixture(existingItem, 1, null)))
            registrar.invoke(
                "insight.intro.service.bind",
                receiver = service,
                args = arrayOf<Any?>(list, NoopContinuation)
            )
            val mount = headers.attachList(list, list, card)
            assertTrue(mount.mountedNatively)
            assertEquals(2, service.backing.size)
            assertEquals(1, service.backing[0].spanSize)
            assertSame(existingItem, service.backing[1].component)
            assertTrue(registrar.hooks.keys.none { it.startsWith("insight.intro.notify.") })
        }

        // 场景 B：setAdapter + 回退 PrependedList 先于 service.bind 到达 -> service.bind 必须剥离 PrependedList，避免双卡片
        run {
            val registrar = PlayerPortTestRegistrar()
            val headers = newHeaders(registrar, contract, servicePlan)
            headers.install()
            val list = newStubRecycler(spanCount = 3)
            val service = IntroServiceViewGroupFixture(listOf(RunningComponentV9Fixture(existingItem, 3, null)))
            val adapter = FakeRecyclerAdapterFixture().apply { items = service.liveAdapterView }
            list.fakeAdapter = adapter
            val mount = headers.attachList(list, list, card)
            // 执行 initial post 模拟回退先包装了 PrependedList
            list.postedActions.toList().forEach(Runnable::run)
            assertTrue(adapter.items is InsightHeaderComponent.PrependedList)
            assertEquals(2, adapter.items.size)

            // 随后 service.bind 到达：应剥离 PrependedList 并以原生 3 列插入，总计仅 1 张 AI 卡片（2 项，不是 3 项！）
            registrar.invoke(
                "insight.intro.service.bind",
                receiver = service,
                args = arrayOf<Any?>(list, NoopContinuation)
            )
            assertTrue(mount.mountedNatively)
            assertFalse(adapter.items is InsightHeaderComponent.PrependedList)
            assertSame(service.liveAdapterView, adapter.items)
            assertEquals(2, service.backing.size)
            assertEquals(3, service.backing[0].spanSize)
            assertSame(existingItem, service.backing[1].component)
        }

        // 场景 C：bind before 时 layoutManager == null，宿主在 bind 内才设置 1 列 GridLayoutManager -> after 阶段应按真实 1 列插入
        run {
            val registrar = PlayerPortTestRegistrar()
            val headers = newHeaders(registrar, contract, servicePlan)
            headers.install()
            val list = newStubRecycler(spanCount = null)
            val service = IntroServiceViewGroupFixture(listOf(RunningComponentV9Fixture(existingItem, 1, null)))
            val mount = headers.attachList(list, list, card)
            registrar.invoke(
                "insight.intro.service.bind",
                receiver = service,
                args = arrayOf<Any?>(list, NoopContinuation)
            ) {
                list.fakeLayoutManager = FakeGridLayoutManagerFixture(1)
                Unit
            }
            assertTrue(mount.mountedNatively)
            assertEquals(2, service.backing.size)
            assertEquals(1, service.backing[0].spanSize)
        }

        // 场景 D：insertAt 同步重入 plan.write / notifyItemRangeInserted -> insertingNatively 屏蔽重入，绝不把 liveAdapterView 滤成静态副本或丢卡片
        run {
            val registrar = PlayerPortTestRegistrar()
            val headers = newHeaders(registrar, contract, servicePlan)
            headers.install()
            val list = newStubRecycler(spanCount = 2)
            val adapter = FakeRecyclerAdapterFixture()
            val writeHookId = "insight.intro.items.${FakeRecyclerAdapterFixture::class.java.name}"
            var notifiedPos: Any? = null
            val service = IntroServiceViewGroupFixture(listOf(RunningComponentV9Fixture(existingItem, 2, null))) { live ->
                registrar.invoke(writeHookId, receiver = adapter, args = arrayOf<Any?>(live)) {
                    @Suppress("UNCHECKED_CAST")
                    adapter.updateData(it[0] as List<Any?>)
                    null
                }
                notifiedPos = registrar.invoke(
                    "insight.intro.notify.notifyItemRangeInserted.2",
                    receiver = adapter,
                    args = arrayOf<Any?>(0, 1)
                ) { it[0] }
            }
            adapter.items = service.liveAdapterView
            list.fakeAdapter = adapter
            val mount = headers.attachList(list, list, card)
            list.postedActions.toList().forEach(Runnable::run)
            assertTrue(adapter.items is InsightHeaderComponent.PrependedList)

            registrar.invoke(
                "insight.intro.service.bind",
                receiver = service,
                args = arrayOf<Any?>(list, NoopContinuation)
            )
            assertTrue(mount.mountedNatively)
            assertSame(service.liveAdapterView, adapter.items)
            assertEquals(2, adapter.items.size)
            assertEquals(0, notifiedPos)
        }
    }

    @Test
    fun fallbackNotifyHooksShiftBackingUpdatesAndSkipAsyncDiffAndWriteDepth() {
        val contract = checkNotNull(
            InsightComponentContract.resolve(loader, continuation, name(NamedComponentFixture::class.java), emptyList())
        )
        val existingItem = Proxy.newProxyInstance(loader, arrayOf(NamedComponentFixture::class.java)) { _, _, _ -> null }
            as NamedComponentFixture
        val card = allocateStub(InsightCard::class.java)
        val registrar = PlayerPortTestRegistrar()
        val headers = newHeaders(registrar, contract, servicePlan = null)
        assertEquals(1, headers.install())

        val list = newStubRecycler(spanCount = 2)
        val backing = mutableListOf<Any?>(existingItem, existingItem)
        val adapter = FakeRecyclerAdapterFixture().apply { items = backing }
        list.fakeAdapter = adapter
        headers.attachList(list, list, card)
        // 触发 initial post 安装回退 PrependedList + notify/diff 钩子
        list.postedActions.toList().forEach(Runnable::run)
        assertTrue(adapter.items is InsightHeaderComponent.PrependedList)
        assertTrue("insight.intro.notify.notifyItemRangeInserted.2" in registrar.hooks)
        assertTrue("insight.intro.diff.onInserted.2" in registrar.hooks)

        // 1. 宿主直接更新 backing 后发 notifyItemRangeInserted(2, 1) -> 应移位为 (3, 1)
        backing.add(existingItem)
        val shiftedPos = registrar.invoke(
            "insight.intro.notify.notifyItemRangeInserted.2",
            receiver = adapter,
            args = arrayOf<Any?>(2, 1)
        ) { it[0] }
        assertEquals(3, shiftedPos)

        // 2. 异步 DiffUtil 经 AdapterListUpdateCallback.onInserted 派发 -> 严禁双倍移位
        var diffDispatchedPos: Any? = null
        val callback = FakeAdapterListUpdateCallbackFixture()
        registrar.invoke("insight.intro.diff.onInserted.2", receiver = callback, args = arrayOf<Any?>(2, 1)) {
            diffDispatchedPos = registrar.invoke(
                "insight.intro.notify.notifyItemRangeInserted.2",
                receiver = adapter,
                args = arrayOf<Any?>(2, 1)
            ) { inner -> inner[0] }
            null
        }
        assertEquals(2, diffDispatchedPos)

        // 3. 越界下标 notifyItemChanged(backing.size) 不移位，避免触发 IndexOutOfBoundsException
        val oobPos = registrar.invoke(
            "insight.intro.notify.notifyItemChanged.1",
            receiver = adapter,
            args = arrayOf<Any?>(backing.size)
        ) { it[0] }
        assertEquals(backing.size, oobPos)

        // 4. plan.write 同步栈内不移位；且 after 后 writeDepth 彻底归零不泄漏
        var syncDispatchedPos: Any? = null
        val writeHookId = "insight.intro.items.${FakeRecyclerAdapterFixture::class.java.name}"
        registrar.invoke(writeHookId, receiver = adapter, args = arrayOf<Any?>(backing)) {
            syncDispatchedPos = registrar.invoke(
                "insight.intro.notify.notifyItemRangeInserted.2",
                receiver = adapter,
                args = arrayOf<Any?>(1, 1)
            ) { inner -> inner[0] }
            @Suppress("UNCHECKED_CAST")
            adapter.updateData(it[0] as List<Any?>)
            null
        }
        assertEquals(1, syncDispatchedPos)

        val afterWritePos = registrar.invoke(
            "insight.intro.notify.notifyItemRangeInserted.2",
            receiver = adapter,
            args = arrayOf<Any?>(1, 1)
        ) { it[0] }
        assertEquals(2, afterWritePos)
    }
}

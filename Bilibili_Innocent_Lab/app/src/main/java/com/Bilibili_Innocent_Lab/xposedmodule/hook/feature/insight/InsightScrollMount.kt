// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.insight

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import io.github.jichuo1.meguviz.android.extensions.removeSelf
import io.github.jichuo1.meguviz.android.extensions.toPx
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Proxy
import java.lang.reflect.Type
import java.lang.reflect.TypeVariable
import java.lang.reflect.WildcardType
import java.util.AbstractList
import java.util.WeakHashMap

/**
 * 宿主 UIComponent 协议的已验证形状。8.89.0 起类名为 `UIComponent` / `UIComponent$ViewEntry`；8.84.0–8.88.0
 * 两者被混淆为 `g` / `g$b`，绑定方法 `bindToView` 被混淆为 `a`，其余成员名保留（Hostlab 38 版矩阵）。
 * 混淆名不跨版本稳定，因此从未混淆的组件基类 [ANCHORS] 的接口按结构反查，不硬编码 `g`。
 */
internal class InsightComponentContract private constructor(val component: Class<*>, val entry: Class<*>, val bind: Method) {
    companion object {
        const val NAMED = "com.bilibili.app.gemini.ui.UIComponent"
        val ANCHORS = listOf("com.bilibili.app.gemini.ui.DataBindingComponent", "com.bilibili.app.gemini.ui.EmptyViewComponent")
        val KEYS = setOf("viewReusingKey", "identityEqualityKey", "contentEqualityKey")
        private const val CREATE = "createViewEntry"
        private const val ROOT = "getRoot"

        fun resolve(loader: ClassLoader, continuation: Class<*>, named: String = NAMED,
            anchors: List<String> = ANCHORS): InsightComponentContract? {
            Lookup.classOrNull(loader, named)?.let { type -> return verify(type, continuation) }
            return anchors.mapNotNull { Lookup.classOrNull(loader, it) }
                .flatMap { anchor -> generateSequence(anchor) { it.superclass }.flatMap { it.interfaces.asSequence() }.toList() }
                .distinct().mapNotNull { verify(it, continuation) }
                .distinctBy { it.component }.singleOrNull()
        }

        /** Proxy 会把接口的全部实例方法（含默认方法）交给处理器；出现未知成员时拒绝，而不是运行期抛错。 */
        fun verify(component: Class<*>, continuation: Class<*>): InsightComponentContract? {
            if (!component.isInterface) return null
            val entry = Lookup.methodOrNull(component, CREATE, Context::class.java, ViewGroup::class.java)?.returnType
                ?.takeIf { it.isInterface } ?: return null
            if (Lookup.methodOrNull(entry, ROOT)?.returnType != View::class.java) return null
            if (instanceMethods(entry).any { it.name != ROOT }) return null
            val members = instanceMethods(component)
            val bind = members.filter { it.parameterTypes.toList() == listOf(entry, continuation) }.singleOrNull() ?: return null
            if (!KEYS.all { key -> members.any { it.name == key && it.parameterCount == 0 } }) return null
            if (members.any { it.name != CREATE && it.name != bind.name && it.name !in KEYS }) return null
            return InsightComponentContract(component, entry, bind)
        }

        private fun instanceMethods(type: Class<*>): List<Method> =
            // KavaMemberLookup 只沿 superclass 枚举；接口要按 superinterfaces 逐个取声明方法，才能覆盖 Proxy 的分派面。
            generateSequence(listOf(type)) { level -> level.flatMap { it.interfaces.toList() }.takeIf { it.isNotEmpty() } }
                .flatten().distinct().flatMap { owner -> Lookup.declaredMethods(owner) { !it.isStatic && !it.isSynthetic } }
                .toList()
    }
}

/** 原生 UIComponent：重用键只返回稳定字符串，宿主进程级 view-type 缓存不持有 Activity/View。 */
internal class InsightHeaderComponent(private val componentType: Class<*>, private val entryType: Class<*>,
    private val unit: Any, private val root: (Context) -> ViewGroup, private val bindName: String = "bindToView",
    private val bind: (ViewGroup) -> Unit) : InvocationHandler {
    private val readRoot = checkNotNull(Lookup.methodOrNull(entryType, "getRoot"))
    val value: Any = Proxy.newProxyInstance(componentType.classLoader, arrayOf(componentType), this)
    override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? = when (method.name) {
        in InsightComponentContract.KEYS -> KEY
        "createViewEntry" -> {
            val container = root(args?.getOrNull(0) as Context); bind(container)
            Proxy.newProxyInstance(entryType.classLoader, arrayOf(entryType)) { entry, call, values -> when (call.name) {
                "getRoot" -> container
                "hashCode" -> System.identityHashCode(entry)
                "equals" -> entry === values?.getOrNull(0)
                "toString" -> KEY
                else -> error("unsupported-insight-entry")
            } }
        }
        bindName -> {
            val entry = args?.getOrNull(0) ?: error("missing-insight-entry")
            val container = readRoot.invoke(entry) as? ViewGroup
                ?: error("invalid-insight-entry")
            bind(container); unit
        }
        "hashCode" -> System.identityHashCode(proxy)
        "equals" -> proxy === args?.getOrNull(0)
        "toString" -> KEY
        else -> error("unsupported-insight-component")
    }
    /**
     * 宿主简介 adapter 的列表是 `IntroRecycleViewService` 内部可变列表的活视图；
     * 用只读活代理而非静态副本前置头部，避免后续异步插入的相关推荐与分页卡片失联。
     */
    internal class PrependedList(
        val header: Any,
        val backing: List<*>
    ) : AbstractList<Any?>(), RandomAccess {
        override val size: Int get() = backing.size + 1
        override fun get(index: Int): Any? = if (index == 0) header else backing[index - 1]
    }

    companion object {
        const val KEY = "com.Bilibili_Innocent_Lab.insight.header"
        private fun isHeader(value: Any?): Boolean =
            value != null && Proxy.isProxyClass(value.javaClass) && Proxy.getInvocationHandler(value) is InsightHeaderComponent

        fun prepend(items: List<*>, header: Any): List<Any?> {
            if (items is PrependedList) {
                return if (items.header === header) items else PrependedList(header, items.backing)
            }
            if (items.any(::isHeader)) {
                return PrependedList(header, items.filterNot(::isHeader))
            }
            return PrependedList(header, items)
        }
    }
}

/**
 * 宿主 `IntroRecycleViewService` 与 `RunningUIComponent` 的结构定位（8.84.0–9.25.0+）。
 *
 * `IntroRecycleViewService` 持有简介列表的唯一真源（`g` / `f209953e`），同时驱动 adapter 活视图、
 * 后续异步插入推荐视频的 `notifyItemRangeInserted`、双列 `SpanSizeLookup` 和 `ItemDecoration`。
 * 在 `bindRecyclerView` 前通过其原生插入入口把 AI Insight 作为 `RunningUIComponent` 插入第 0 项，
 * 不替换 adapter 内部列表，所有下标、分隔线、跨列与续页加载全部与宿主保持一致。
 */
internal class InsightIntroServicePlan private constructor(
    val serviceClass: Class<*>,
    val bindMethod: Method,
    private val insertMethod: Method,
    private val listFirst: Boolean,
    private val runningConstructor: Constructor<*>,
    private val hasSpanSize: Boolean
) {
    fun createRunning(component: Any, spanSize: Int = DEFAULT_FULL_WIDTH_SPAN): Any = if (hasSpanSize) {
        runningConstructor.newInstance(component, spanSize.coerceAtLeast(1), null)
    } else {
        runningConstructor.newInstance(component, null)
    }

    fun insertAt(service: Any, index: Int, runningComponent: Any) {
        val single = listOf(runningComponent)
        if (listFirst) insertMethod.invoke(service, single, index)
        else insertMethod.invoke(service, index, single)
    }

    companion object {
        const val SERVICE = "com.bilibili.ship.theseus.united.page.intro.IntroRecycleViewService"
        const val RUNNING = "com.bilibili.app.gemini.ui.RunningUIComponent"
        private const val FUNCTION1 = "kotlin.jvm.functions.Function1"
        internal const val DEFAULT_FULL_WIDTH_SPAN = 2

        fun resolve(
            loader: ClassLoader,
            recycler: Class<*>,
            continuation: Class<*>,
            component: Class<*>,
            serviceName: String = SERVICE,
            runningName: String = RUNNING
        ): InsightIntroServicePlan? {
            val serviceClass = Lookup.classOrNull(loader, serviceName) ?: return null
            val runningClass = Lookup.classOrNull(loader, runningName) ?: return null
            val function1 = Lookup.classOrNull(loader, FUNCTION1) ?: return null
            val intType = Int::class.javaPrimitiveType ?: return null
            val ctor3 = Lookup.constructorOrNull(runningClass, component, intType, function1)
            val ctor2 = if (ctor3 == null) Lookup.constructorOrNull(runningClass, component, function1) else null
            val runningCtor = ctor3 ?: ctor2 ?: return null
            val bindMethod = Lookup.declaredMethods(serviceClass, true) { method ->
                !method.isStatic && !method.isSynthetic && isBindSignature(method, recycler, continuation)
            }.singleOrNull() ?: return null
            val insertCandidates = Lookup.declaredMethods(serviceClass, true) { method ->
                !method.isStatic && !method.isSynthetic && method.returnType == Void.TYPE &&
                    isInsertSignature(method, intType, runningClass)
            }
            val insertMethod = insertCandidates.singleOrNull() ?: return null
            val listFirst = insertMethod.parameterTypes[0] == List::class.java
            return InsightIntroServicePlan(
                serviceClass = serviceClass,
                bindMethod = bindMethod,
                insertMethod = insertMethod,
                listFirst = listFirst,
                runningConstructor = runningCtor,
                hasSpanSize = ctor3 != null
            )
        }

        private fun isBindSignature(method: Method, recycler: Class<*>, continuation: Class<*>): Boolean {
            val params = method.parameterTypes
            return when (params.size) {
                1 -> method.returnType == Void.TYPE && recycler.isAssignableFrom(params[0])
                2 -> method.returnType == Any::class.java &&
                    recycler.isAssignableFrom(params[0]) &&
                    params[1] == continuation
                else -> false
            }
        }

        private fun isInsertSignature(method: Method, intType: Class<*>, runningClass: Class<*>): Boolean {
            val params = method.parameterTypes
            if (params.size != 2) return false
            val listIndex = when {
                params[0] == List::class.java && params[1] == intType -> 0
                params[0] == intType && params[1] == List::class.java -> 1
                else -> return false
            }
            val genericList = runCatching { method.genericParameterTypes.getOrNull(listIndex) }.getOrNull()
            return acceptsRunningListType(genericList, runningClass)
        }

        private fun acceptsRunningListType(genericType: Type?, runningClass: Class<*>): Boolean {
            val parameterized = genericType as? ParameterizedType ?: return true
            val elementArg = parameterized.actualTypeArguments.singleOrNull() ?: return true
            return when (elementArg) {
                is Class<*> -> elementArg.isAssignableFrom(runningClass)
                is WildcardType -> elementArg.upperBounds.all { bound ->
                    bound !is Class<*> || bound.isAssignableFrom(runningClass)
                } && elementArg.lowerBounds.all { bound ->
                    bound !is Class<*> || runningClass.isAssignableFrom(bound)
                }
                is TypeVariable<*> -> elementArg.bounds.all { bound ->
                    bound !is Class<*> || bound.isAssignableFrom(runningClass)
                }
                else -> true
            }
        }
    }
}

private fun createHeaderContainer(context: Context): ViewGroup = FrameLayout(context).apply {
    layoutParams = ViewGroup.LayoutParams(-1, -2)
    val inset = 8.toPx(context)
    setPadding(inset, inset, inset, inset)
}

/** 复用同一 `IntroRecycleViewService` 实例跨视图重建时的头部槽位；仅弱引用当前挂载，不泄漏 View/Activity。 */
internal class InsightHeaderSlot(
    contract: InsightComponentContract,
    unit: Any
) {
    private var activeMount: WeakReference<InsightScrollMount>? = null
    private var lastContainer: WeakReference<ViewGroup>? = null
    private val header = InsightHeaderComponent(
        contract.component,
        contract.entry,
        unit,
        ::createHeaderContainer,
        contract.bind.name
    ) { container ->
        lastContainer = WeakReference(container)
        activeMount?.get()?.bindInto(container)
    }
    val component: Any get() = header.value

    fun bindMount(mount: InsightScrollMount) {
        activeMount = WeakReference(mount)
        val container = lastContainer?.get() ?: return
        if (container.isAttachedToWindow) mount.bindInto(container)
    }

    fun unbindMount(mount: InsightScrollMount) {
        if (activeMount?.get() === mount) activeMount = null
    }
}

/** 保留宿主 adapter 与所有原生项；优先经 IntroRecycleViewService 原生插入，缺失时回退到活列表代理 + 通知位偏平移。 */
internal class InsightIntroHeaders internal constructor(
    private val environment: HookEnvironment,
    private val recycler: Class<*>,
    private val adapterType: Class<*>,
    private val getAdapter: Method,
    private val getLayoutManager: Method?,
    private val gridLayoutManagerClass: Class<*>?,
    private val getSpanCount: Method?,
    private val adapterListUpdateCallbackClass: Class<*>?,
    private val contract: InsightComponentContract,
    private val unit: Any,
    private val scrollTo: Method,
    private val servicePlan: InsightIntroServicePlan?
) {
    private val component: Class<*> get() = contract.component
    private val stateLock = Any()
    private val owners = WeakHashMap<View, WeakReference<InsightScrollMount>>()
    private val adapters = WeakHashMap<Any, WeakReference<InsightScrollMount>>()
    private val boundServices = WeakHashMap<View, WeakReference<Any>>()
    private val serviceSlots = WeakHashMap<Any, InsightHeaderSlot>()
    private val writeDepth = WeakHashMap<Any, Int>()
    private val plans = mutableMapOf<Class<*>, InsightAdapterItems?>()
    private val hooked = mutableSetOf<Method>()
    private val hookedNotifyIds = mutableSetOf<String>()
    private val diffCallbackDepth = ThreadLocal<Int>()

    fun install(): Int {
        var count = 0
        servicePlan?.let { plan ->
            environment.registrar.exact(
                "insight.intro.service.bind",
                plan.serviceClass,
                plan.bindMethod.name,
                *plan.bindMethod.parameterTypes
            ) {
                before {
                    HostThreadGuard.run("insight.header.service") {
                        val service = instance ?: return@run
                        val list = argOrNull(0) as? View ?: return@run
                        val mount = synchronized(stateLock) {
                            boundServices[list] = WeakReference(service)
                            owners[list]?.get()
                        } ?: return@run
                        // 若 bindRecyclerView 尚未设置 LayoutManager，延后到 after 读取宿主真实 GridLayoutManager.spanCount。
                        if (hasLayoutManager(list)) {
                            mountNatively(plan, service, list, mount)
                        }
                    }
                }
                after {
                    if (hasThrowable) return@after
                    HostThreadGuard.run("insight.header.service.after") {
                        val service = instance ?: return@run
                        val list = argOrNull(0) as? View ?: return@run
                        val mount = synchronized(stateLock) {
                            boundServices[list] = WeakReference(service)
                            owners[list]?.get()
                        } ?: return@run
                        if (!mount.mountedNatively) {
                            mountNatively(plan, service, list, mount)
                        }
                    }
                }
            }
            count++
        }
        environment.registrar.exact("insight.intro.adapter", recycler, "setAdapter", adapterType) { after {
            if (!hasThrowable) (instance as? View)?.let { list ->
                val mount = synchronized(stateLock) { owners[list]?.get() } ?: return@let
                observe(list, mount)
            }
        } }
        return count + 1
    }

    fun attach(root: ViewGroup, card: InsightCard): InsightScrollMount? {
        // 宿主资源只能按宿主包名解析，模块 R.id 不包含这份布局。
        val id = root.resources.getIdentifier("recycler", "id", root.context.packageName)
        val list = root.findViewById<View>(id) as? ViewGroup ?: return null
        if (!recycler.isInstance(list)) return null
        return attachList(root, list, card)
    }

    internal fun attachList(root: ViewGroup, list: ViewGroup, card: InsightCard): InsightScrollMount {
        val mount = InsightScrollMount(root, list, card, contract, unit, scrollTo) { observe(list, it) }
        environment.logInfo("insight.header.attach", "AI Insight header attached")
        val boundService = synchronized(stateLock) {
            owners[list] = WeakReference(mount)
            boundServices[list]?.get()
        }
        val plan = servicePlan
        if (plan != null && boundService != null) {
            mountNatively(plan, boundService, list, mount)
        }
        if (!mount.mountedNatively) {
            observe(list, mount)
        }
        return mount
    }

    private fun hasLayoutManager(list: View): Boolean {
        val managerMethod = getLayoutManager ?: return true
        return runCatching { managerMethod.invoke(list) != null }.getOrDefault(false)
    }

    internal fun resolveFullWidthSpan(list: View): Int {
        val managerMethod = getLayoutManager ?: return InsightIntroServicePlan.DEFAULT_FULL_WIDTH_SPAN
        val gridClass = gridLayoutManagerClass ?: return InsightIntroServicePlan.DEFAULT_FULL_WIDTH_SPAN
        val spanMethod = getSpanCount ?: return InsightIntroServicePlan.DEFAULT_FULL_WIDTH_SPAN
        val lm = runCatching { managerMethod.invoke(list) }.getOrNull() ?: return InsightIntroServicePlan.DEFAULT_FULL_WIDTH_SPAN
        if (!gridClass.isInstance(lm)) return InsightIntroServicePlan.DEFAULT_FULL_WIDTH_SPAN
        val count = runCatching { spanMethod.invoke(lm) as? Int }.getOrNull() ?: return InsightIntroServicePlan.DEFAULT_FULL_WIDTH_SPAN
        return count.takeIf { it >= 1 } ?: InsightIntroServicePlan.DEFAULT_FULL_WIDTH_SPAN
    }

    private fun mountNatively(
        plan: InsightIntroServicePlan,
        service: Any,
        list: View,
        mount: InsightScrollMount
    ) {
        if (mount.closed) return
        val existing = synchronized(stateLock) { serviceSlots[service] }
        if (existing != null) {
            existing.bindMount(mount)
            mount.markMountedNatively(existing)
            unwrapFallbackHeaderIfPresent(list)
            return
        }
        val slot = InsightHeaderSlot(contract, unit)
        slot.bindMount(mount)
        val running = plan.createRunning(slot.component, resolveFullWidthSpan(list))
        // insertAt 期间屏蔽回退 write/notify 钩子重入，防止同步 updateData 误把活视图滤成静态副本；失败仅撤销屏蔽不脏置位。
        mount.insertingNatively = true
        try {
            plan.insertAt(service, 0, running)
        } finally {
            mount.insertingNatively = false
        }
        synchronized(stateLock) { serviceSlots[service] = slot }
        // 插入成功后先标定 mountedNatively 再剥离可能抢先挂载的回退 PrependedList，杜绝双卡片且失败不留脏态。
        mount.markMountedNatively(slot)
        unwrapFallbackHeaderIfPresent(list)
        environment.logInfo("insight.header.service.insert", "AI Insight header inserted into IntroRecycleViewService")
    }

    private fun unwrapFallbackHeaderIfPresent(list: View) {
        try {
            val adapter = getAdapter.invoke(list) ?: return
            val adapterPlan = synchronized(stateLock) { plans[adapter.javaClass] } ?: return
            val current = adapterPlan.read(adapter) as? InsightHeaderComponent.PrependedList ?: return
            adapterPlan.write.invoke(adapter, current.backing)
        } catch (_: Throwable) {
            // 解包失败不影响原生路径，后续宿主刷新会覆盖。
        }
    }

    private fun observe(list: View, mount: InsightScrollMount) = HostThreadGuard.run("insight.header.adapter") {
        if (mount.closed || mount.mountedNatively) return@run
        val adapter = getAdapter.invoke(list) ?: return@run
        val type = adapter.javaClass
        environment.logInfo("insight.header.adapter.${type.name}", "AI Insight header adapter=${type.name}")
        val cached = synchronized(stateLock) {
            if (plans.containsKey(type)) true to plans[type] else false to null
        }
        val plan = if (cached.first) {
            cached.second
        } else {
            val resolved = InsightAdapterItems.resolve(type)
            environment.logInfo("insight.header.plan.${type.name}",
                "AI Insight header plan read=${resolved?.readKind ?: "none"} write=${resolved != null}")
            synchronized(stateLock) { plans.getOrPut(type) { resolved } }
        } ?: return@run
        val shouldHookWrite = synchronized(stateLock) {
            adapters[adapter] = WeakReference(mount)
            hooked.add(plan.write)
        }
        if (shouldHookWrite) environment.registrar.exact("insight.intro.items.${type.name}",
            plan.write.declaringClass, plan.write.name, *plan.write.parameterTypes) {
            before {
                val hostAdapter = instance ?: return@before
                val target = synchronized(stateLock) { adapters[hostAdapter]?.get() } ?: return@before
                if (target.closed || target.mountedNatively || target.insertingNatively) return@before
                val items = argOrNull(0) as? List<*> ?: return@before
                ensureFallbackNotifyHooks()
                target.beforeUpdate()
                val updated = target.items(items)
                setArg(0, updated)
                // 仅在 setArg 完成后最后一步入栈 writeDepth，避免 before 抛异常跳过 after 导致深度永久泄漏。
                synchronized(stateLock) {
                    writeDepth[hostAdapter] = (writeDepth[hostAdapter] ?: 0) + 1
                }
                setObjectExtra(EXTRA_WRITE_DEPTH_PUSHED, true)
                environment.logInfo("insight.header.items", "AI Insight header items=${updated.size}")
            }
            after {
                if (getObjectExtra(EXTRA_WRITE_DEPTH_PUSHED) != true) return@after
                val hostAdapter = instance ?: return@after
                synchronized(stateLock) {
                    val depth = writeDepth[hostAdapter] ?: return@synchronized
                    if (depth <= 1) writeDepth.remove(hostAdapter) else writeDepth[hostAdapter] = depth - 1
                }
            }
        }
        // 数据可能先于 setAdapter 到达；下一次主线程任务补入，避开 RecyclerView 正在布局的阶段。
        list.post(HostThreadGuard.runnable("insight.header.initial") {
            if (!mount.closed && !mount.mountedNatively && getAdapter.invoke(list) === adapter) {
                val items = plan.read(adapter) ?: return@runnable
                if (items.any { it == null || !component.isInstance(it) }) return@runnable
                if (items.firstOrNull() !== mount.component) {
                    ensureFallbackNotifyHooks()
                    mount.beforeUpdate(); plan.write.invoke(adapter, mount.items(items))
                }
            }
        })
    }

    /** 仅在实际进入回退 PrependedList 路径时懒安装，并同步追踪 AdapterListUpdateCallback 避免异步 DiffUtil 双倍移位。 */
    private fun ensureFallbackNotifyHooks() {
        val intType = Int::class.javaPrimitiveType ?: return
        val objType = Any::class.java
        adapterListUpdateCallbackClass?.let { callbackClass ->
            val diffMethods = listOf(
                "onInserted" to arrayOf<Class<*>>(intType, intType),
                "onRemoved" to arrayOf<Class<*>>(intType, intType),
                "onMoved" to arrayOf<Class<*>>(intType, intType),
                "onChanged" to arrayOf<Class<*>>(intType, intType, objType)
            )
            for ((name, params) in diffMethods) {
                val hookId = "insight.intro.diff.$name.${params.size}"
                val shouldInstall = synchronized(stateLock) { hookId !in hookedNotifyIds }
                if (!shouldInstall) continue
                val method = Lookup.methodOrNull(callbackClass, name, *params) ?: continue
                runCatching {
                    environment.registrar.exact(hookId,
                        method.declaringClass, method.name, *method.parameterTypes) {
                        before {
                            val next = (diffCallbackDepth.get() ?: 0) + 1
                            setObjectExtra(EXTRA_DIFF_DEPTH_PUSHED, true)
                            diffCallbackDepth.set(next)
                        }
                        after {
                            if (getObjectExtra(EXTRA_DIFF_DEPTH_PUSHED) != true) return@after
                            val cur = (diffCallbackDepth.get() ?: 0) - 1
                            if (cur <= 0) diffCallbackDepth.remove() else diffCallbackDepth.set(cur)
                        }
                    }
                    synchronized(stateLock) { hookedNotifyIds += hookId }
                }.onFailure { err ->
                    environment.logError("insight.header.diff.err", "AI Insight diff callback hook($hookId) failed: $err")
                }
            }
        }
        val overloads = listOf(
            NotifyOverload("notifyItemInserted", arrayOf<Class<*>>(intType), shiftSecond = false, allowEndIndex = true),
            NotifyOverload("notifyItemRangeInserted", arrayOf<Class<*>>(intType, intType), shiftSecond = false, allowEndIndex = true),
            NotifyOverload("notifyItemRemoved", arrayOf<Class<*>>(intType), shiftSecond = false, allowEndIndex = true),
            NotifyOverload("notifyItemRangeRemoved", arrayOf<Class<*>>(intType, intType), shiftSecond = false, allowEndIndex = true),
            NotifyOverload("notifyItemChanged", arrayOf<Class<*>>(intType), shiftSecond = false, allowEndIndex = false),
            NotifyOverload("notifyItemChanged", arrayOf<Class<*>>(intType, objType), shiftSecond = false, allowEndIndex = false),
            NotifyOverload("notifyItemRangeChanged", arrayOf<Class<*>>(intType, intType), shiftSecond = false, allowEndIndex = false),
            NotifyOverload("notifyItemRangeChanged", arrayOf<Class<*>>(intType, intType, objType), shiftSecond = false, allowEndIndex = false),
            NotifyOverload("notifyItemMoved", arrayOf<Class<*>>(intType, intType), shiftSecond = true, allowEndIndex = false)
        )
        for (overload in overloads) {
            val hookId = "insight.intro.notify.${overload.name}.${overload.params.size}"
            val shouldInstall = synchronized(stateLock) { hookId !in hookedNotifyIds }
            if (!shouldInstall) continue
            val method = Lookup.methodOrNull(adapterType, overload.name, *overload.params) ?: continue
            runCatching {
                environment.registrar.exact(hookId,
                    method.declaringClass, method.name, *method.parameterTypes) {
                    before {
                        if ((diffCallbackDepth.get() ?: 0) > 0) return@before
                        val hostAdapter = instance ?: return@before
                        val targetAndPlan = synchronized(stateLock) {
                            if ((writeDepth[hostAdapter] ?: 0) > 0) return@synchronized null
                            val target = adapters[hostAdapter]?.get() ?: return@synchronized null
                            if (target.closed || target.mountedNatively || target.insertingNatively) return@synchronized null
                            val plan = plans[hostAdapter.javaClass] ?: return@synchronized null
                            target to plan
                        } ?: return@before
                        val prepended = targetAndPlan.second.read(hostAdapter) as? InsightHeaderComponent.PrependedList
                            ?: return@before
                        val backingSize = prepended.backing.size
                        val first = argOrNull(0) as? Int ?: return@before
                        val maxFirst = if (overload.allowEndIndex) backingSize else backingSize - 1
                        if (first !in 0..maxFirst) return@before
                        if (overload.shiftSecond) {
                            val second = argOrNull(1) as? Int ?: return@before
                            if (second !in 0 until backingSize) return@before
                            setArg(0, first + 1)
                            setArg(1, second + 1)
                        } else {
                            setArg(0, first + 1)
                        }
                    }
                }
                synchronized(stateLock) { hookedNotifyIds += hookId }
            }.onFailure { err ->
                environment.logError("insight.header.notify.err", "AI Insight notify hook($hookId) failed: $err")
            }
        }
    }

    private class NotifyOverload(
        val name: String,
        val params: Array<Class<*>>,
        val shiftSecond: Boolean,
        val allowEndIndex: Boolean
    )

    companion object {
        private const val EXTRA_WRITE_DEPTH_PUSHED = "insight.intro.write_depth_pushed"
        private const val EXTRA_DIFF_DEPTH_PUSHED = "insight.intro.diff_depth_pushed"

        fun resolve(environment: HookEnvironment): InsightIntroHeaders? = runCatching {
            val loader = environment.classLoader ?: return null
            val recycler = Lookup.classOrNull(loader, "androidx.recyclerview.widget.RecyclerView") ?: return null
            val adapter = Lookup.classOrNull(loader, "androidx.recyclerview.widget.RecyclerView\$Adapter") ?: return null
            val continuation = Lookup.classOrNull(loader, "kotlin.coroutines.Continuation") ?: return null
            val contract = InsightComponentContract.resolve(loader, continuation) ?: return null
            val unitClass = Lookup.classOrNull(loader, "kotlin.Unit") ?: return null
            val unit = Lookup.fieldOrNull(unitClass, "INSTANCE")?.get(null) ?: return null
            val gridClass = Lookup.classOrNull(loader, "androidx.recyclerview.widget.GridLayoutManager")
            val getSpanCount = gridClass?.let { Lookup.inheritedMethodOrNull(it, "getSpanCount") }
            val callbackClass = Lookup.classOrNull(loader, "androidx.recyclerview.widget.AdapterListUpdateCallback")
            val servicePlan = InsightIntroServicePlan.resolve(loader, recycler, continuation, contract.component)
            InsightIntroHeaders(
                environment = environment,
                recycler = recycler,
                adapterType = adapter,
                getAdapter = Lookup.inheritedMethodOrNull(recycler, "getAdapter") ?: return null,
                getLayoutManager = Lookup.inheritedMethodOrNull(recycler, "getLayoutManager"),
                gridLayoutManagerClass = gridClass,
                getSpanCount = getSpanCount,
                adapterListUpdateCallbackClass = callbackClass,
                contract = contract,
                unit = unit,
                scrollTo = Lookup.inheritedMethodOrNull(recycler, "scrollToPosition", Int::class.javaPrimitiveType!!)
                    ?: return null,
                servicePlan = servicePlan
            )
        }.getOrNull()
    }
}

internal class InsightScrollMount(private val owner: View, private val list: View, private val card: InsightCard,
    private val contract: InsightComponentContract, private val unit: Any, private val scrollTo: Method,
    private val attached: (InsightScrollMount) -> Unit) : AutoCloseable {
    var closed = false; private set
    @Volatile var mountedNatively = false; private set
    @Volatile internal var insertingNatively = false
    private var nativeSlot: InsightHeaderSlot? = null
    private val header by lazy(LazyThreadSafetyMode.NONE) {
        InsightHeaderComponent(contract.component, contract.entry, unit, ::createHeaderContainer, contract.bind.name, ::bindInto)
    }
    val component: Any get() = header.value
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { attached(this@InsightScrollMount) }
        override fun onViewDetachedFromWindow(v: View) = Unit
    }
    init { owner.addOnAttachStateChangeListener(attachment) }
    private var inserted = false
    fun markMountedNatively(slot: InsightHeaderSlot) {
        mountedNatively = true
        nativeSlot = slot
    }
    fun bindInto(container: ViewGroup) {
        if (!closed && card.parent !== container) {
            card.removeSelf()
            container.removeAllViews(); container.addView(card, ViewGroup.LayoutParams(-1, -2))
        }
    }
    fun beforeUpdate() {
        if (inserted) return
        inserted = true
        // DiffUtil 会保留原首项锚点，把新插入的入口留在屏幕上方；仅首次且原本在顶部时恢复第 0 项。
        if (!list.canScrollVertically(-1)) list.post(HostThreadGuard.runnable("insight.header.top") {
            if (!closed) scrollTo.invoke(list, 0)
        })
    }
    fun items(original: List<*>): List<Any?> = InsightHeaderComponent.prepend(original, component)
    override fun close() {
        if (closed) return
        closed = true; owner.removeOnAttachStateChangeListener(attachment)
        nativeSlot?.unbindMount(this); nativeSlot = null
        card.dispose(); card.removeSelf()
    }
}

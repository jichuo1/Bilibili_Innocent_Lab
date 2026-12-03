package com.Bilibili_Innocent_Lab.xposedmodule.hook.coordinator

import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.HookExceptionPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookHandle
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookParam
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.PhysicalHookFrame
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.PhysicalHookHandle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.PhysicalHookInstaller
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 底层物理 Hook 安装桥：将协调器与具体运行时解耦，既可接 [com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookRuntime]，
 * 也可在纯 JVM 单元测试中替换为确定性桩实现。
 */
internal fun interface NativePhysicalHookBridge {
    fun install(
        slotId: String,
        executable: Executable,
        policy: HookExceptionPolicy,
        configure: ModernMemberHookCreator.() -> Unit
    ): ModernHookHandle
}

/**
 * 跨原生功能与插件桥接的显式优先级规则。
 *
 * 数值越大越靠外层：`before` 先执行、`after` 后执行（严格嵌套拦截器语义）。
 */
internal object NativeHookPriority {
    /** 安全/无痕短路径边界（如禁止广播遥测），必须先于通用云控冻结规则执行。 */
    const val SECURITY_BOUNDARY = 30

    /**
     * 音频管线外层：插帧的 AudioTrack 静音补偿/丢帧偏移调整必须在 AudioRescue 拿锁做 DSP 之前执行，
     * 避免在 AudioRescue 持锁重入或对即将丢弃的 PCM 块白做 DSP。
     */
    const val AUDIO_PIPELINE_OUTER = 20

    /**
     * Compose `LayoutNode#setModifier` 内层语义/居中装饰优先包裹原始 Modifier，
     * 让 `HostComposeChromeHooks` 始终作为最外层写入并完成 `nativeApplied` 记账，
     * 还原玻璃材质时也不会误伤底栏语义或顶栏居中。
     */
    const val COMPOSE_MODIFIER_INNER = 10

    /** 默认原生业务 Hook 优先级：同一优先级内严格按注册先后顺序执行。 */
    const val DEFAULT_NATIVE = 0

    /** 插件共享调度桥：位于原生核心安全/净化边界内侧，且共用同一物理 Hook。 */
    const val PLUGIN_BRIDGE = -100

    fun resolve(id: String, explicitPriority: Int? = null): Int {
        if (explicitPriority != null) return explicitPriority
        return when {
            id.startsWith("incognito.broadcast.") -> SECURITY_BOUNDARY
            id.startsWith("frame_interpolation.audio.write") -> AUDIO_PIPELINE_OUTER
            id == "host_chrome.compose.item_semantics" ||
                id == "home.top.centering.position" -> COMPOSE_MODIFIER_INNER
            else -> DEFAULT_NATIVE
        }
    }
}

/**
 * 进程级原生功能间协调器（Native Hook Coordinator），并与插件侧 [com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.SharedHookDispatcher]
 * 共享底层物理 Hook 槽位：
 *
 * 1. **物理 Hook 合并**：同一 `(Executable, HookExceptionPolicy)` 无论被多少原生功能或插件订阅，
 *    在进程内至多挂载 1 个底层 LibXposed 物理拦截器，消除 ART 多层跳板与重复 `ModernHookParam` 分配；
 * 2. **单订阅零额外开销**：槽内只有 1 个原生订阅者时保持原有的特化形态（含 SDK 常量/成功通道），
 *    仅在出现第 2 个订阅者（原生或插件）时原地原子升级为多路复用形态；
 * 3. **无锁热路径分发**：所有槽位使用 `@Volatile` 不可变 [DispatchPlan] 快照，热路径零锁、零列表拷贝；
 * 4. **严格语义与故障隔离**：保留外→内 `before`（含参数链式传递与短路）、单次 `proceed`、内→外 LIFO `after`、
 *    按订阅者隔离的惰性 `setObjectExtra`、以及 `PROTECT_HOST` 下单订阅异常不连累同点其他功能/宿主并准确归因。
 */
internal class NativeHookCoordinator(
    private val physicalBridge: NativePhysicalHookBridge,
    private val onFaultOwner: (String) -> Unit = {}
) {
    internal data class Diagnostics(
        val physicalHookCount: Int,
        val logicalSubscriptionCount: Int,
        val coalescedSlotCount: Int,
        val pluginBridgedSlotCount: Int
    )

    private data class SlotKey(
        val executable: Executable,
        val policy: HookExceptionPolicy
    )

    private enum class PhysicalShape {
        NONE,
        SINGLE_SPECIALIZED,
        MULTI_BEFORE_ONLY,
        MULTI_AFTER_ONLY,
        MULTI_AROUND
    }

    private class Entry(
        val entryId: String,
        val sequence: Long,
        val priority: Int,
        val isPluginBridge: Boolean,
        val faultOwner: String?,
        val policy: HookExceptionPolicy,
        val configure: ModernMemberHookCreator.() -> Unit,
        val before: (ModernHookParam.() -> Unit)?,
        val after: (ModernHookParam.() -> Unit)?,
        val replace: (ModernHookParam.() -> Any?)?,
        val isConstantReplacement: Boolean,
        val constantResult: Any?,
        val isSuccessReplacement: Boolean,
        val successResult: Any?,
        val normalizer: (Any?) -> Any?
    ) {
        val hasBeforePhase: Boolean
            get() = isConstantReplacement || replace != null || before != null

        val hasAfterPhase: Boolean
            get() = isSuccessReplacement || after != null
    }

    private class DispatchPlan(
        val entries: Array<Entry>,
        val hasBeforePhase: Boolean,
        val hasAfterPhase: Boolean
    )

    private class DispatchState(
        val plan: DispatchPlan,
        val enteredMask: Long,
        val enteredOverflow: BooleanArray?,
        val lastEntered: Int
    ) {
        fun isEntered(index: Int): Boolean = if (index < 64) {
            (enteredMask and (1L shl index)) != 0L
        } else {
            enteredOverflow?.getOrNull(index - 64) == true
        }
    }

    private class MemberSlot(
        val key: SlotKey,
        val slotId: String
    ) {
        val entries = ArrayList<Entry>(2)
        var physicalHandle: ModernHookHandle? = null
        var shape: PhysicalShape = PhysicalShape.NONE

        @Volatile
        var plan: DispatchPlan = EMPTY_PLAN
    }

    private val lock = Any()
    private val nextSequence = AtomicLong(1L)
    private val slots = ConcurrentHashMap<SlotKey, MemberSlot>()

    fun install(
        id: String,
        executable: Executable,
        exceptionPolicy: HookExceptionPolicy = HookExceptionPolicy.PROTECT_HOST,
        priority: Int? = null,
        block: ModernMemberHookCreator.() -> Unit
    ): ModernHookHandle {
        val creator = ModernMemberHookCreator(executable).apply(block)
        val faultOwner = creator.faultOwner?.takeIf { exceptionPolicy == HookExceptionPolicy.PROTECT_HOST }
        val resolvedPriority = NativeHookPriority.resolve(id, priority)
        val entry = Entry(
            entryId = id,
            sequence = nextSequence.getAndIncrement(),
            priority = resolvedPriority,
            isPluginBridge = false,
            faultOwner = faultOwner,
            policy = exceptionPolicy,
            configure = block,
            before = creator.declaredBefore,
            after = creator.declaredAfter,
            replace = creator.declaredReplacement,
            isConstantReplacement = creator.isConstantReplacement,
            constantResult = creator.declaredConstantResult,
            isSuccessReplacement = creator.isSuccessReplacement,
            successResult = creator.declaredSuccessResult,
            normalizer = creator::normalizeResult
        )
        return installEntry(SlotKey(executable, exceptionPolicy), entry)
    }

    /**
     * 为插件侧 [com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.SharedHookDispatcher] 提供统一物理 Hook 桥：
     * 插件订阅自动汇入同一 `Executable` 的 `PROTECT_HOST` 槽位，不再向框架叠加第二条物理 Hook。
     */
    fun asPluginPhysicalInstaller(): PhysicalHookInstaller = PhysicalHookInstaller { member, onBeforeFrame, onAfterFrame ->
        val paramCount = member.parameterCount
        val entryId = "plugin.bridge:${memberKeyOf(member)}"
        val configure: ModernMemberHookCreator.() -> Unit = {
            before {
                val frame = ReusableParamFrame(this, paramCount)
                setObjectExtra(PLUGIN_FRAME_KEY, frame)
                onBeforeFrame(frame)
            }
            after {
                val existing = getObjectExtra(PLUGIN_FRAME_KEY) as? ReusableParamFrame
                val frame = if (existing != null) {
                    existing.forAfterPhase()
                    existing
                } else {
                    ReusableParamFrame(this, paramCount).apply { forAfterPhase() }
                }
                onAfterFrame(frame)
            }
        }
        val creator = ModernMemberHookCreator(member).apply(configure)
        val entry = Entry(
            entryId = entryId,
            sequence = nextSequence.getAndIncrement(),
            priority = NativeHookPriority.PLUGIN_BRIDGE,
            isPluginBridge = true,
            faultOwner = null,
            policy = HookExceptionPolicy.PROTECT_HOST,
            configure = configure,
            before = creator.declaredBefore,
            after = creator.declaredAfter,
            replace = null,
            isConstantReplacement = false,
            constantResult = null,
            isSuccessReplacement = false,
            successResult = null,
            normalizer = creator::normalizeResult
        )
        val handle = installEntry(SlotKey(member, HookExceptionPolicy.PROTECT_HOST), entry)
        object : PhysicalHookHandle {
            override fun unhook() {
                handle.unhook()
            }
        }
    }

    fun diagnostics(): Diagnostics = synchronized(lock) {
        var physical = 0
        var logical = 0
        var coalesced = 0
        var pluginBridged = 0
        for (slot in slots.values) {
            if (slot.physicalHandle != null) physical++
            val size = slot.entries.size
            logical += size
            if (size > 1) coalesced++
            if (slot.entries.any { it.isPluginBridge }) pluginBridged++
        }
        Diagnostics(
            physicalHookCount = physical,
            logicalSubscriptionCount = logical,
            coalescedSlotCount = coalesced,
            pluginBridgedSlotCount = pluginBridged
        )
    }

    fun summary(): String {
        val d = diagnostics()
        return "physical=${d.physicalHookCount},logical=${d.logicalSubscriptionCount}," +
            "coalesced=${d.coalescedSlotCount},pluginBridged=${d.pluginBridgedSlotCount}"
    }

    private fun installEntry(key: SlotKey, entry: Entry): ModernHookHandle {
        synchronized(lock) {
            val slot = slots.getOrPut(key) { MemberSlot(key, slotIdOf(key)) }
            val previousIndex = slot.entries.indexOfFirst { it.entryId == entry.entryId }
            val previousEntry = if (previousIndex >= 0) slot.entries[previousIndex] else null
            if (previousIndex >= 0) {
                slot.entries[previousIndex] = entry
            } else {
                slot.entries += entry
            }
            sortEntriesLocked(slot.entries)
            val newPlan = buildPlan(slot.entries)
            val desiredShape = desiredShapeFor(newPlan)
            val previousPlan = slot.plan
            slot.plan = newPlan
            try {
                syncPhysicalLocked(slot, desiredShape)
            } catch (failure: Throwable) {
                if (previousEntry != null) {
                    val rollbackIndex = slot.entries.indexOfFirst { it === entry }
                    if (rollbackIndex >= 0) slot.entries[rollbackIndex] = previousEntry
                    sortEntriesLocked(slot.entries)
                } else {
                    slot.entries.remove(entry)
                }
                slot.plan = previousPlan
                if (slot.entries.isEmpty() && slot.physicalHandle == null) {
                    slots.remove(key, slot)
                }
                throw failure
            }
        }
        return ModernHookHandle { removeEntry(key, entry) }
    }

    private fun removeEntry(key: SlotKey, entry: Entry) {
        var handleToUnhook: ModernHookHandle? = null
        synchronized(lock) {
            val slot = slots[key] ?: return
            if (!slot.entries.remove(entry)) return
            if (slot.entries.isEmpty()) {
                slot.plan = EMPTY_PLAN
                slot.shape = PhysicalShape.NONE
                handleToUnhook = slot.physicalHandle
                slot.physicalHandle = null
                slots.remove(key, slot)
            } else {
                val newPlan = buildPlan(slot.entries)
                slot.plan = newPlan
                val desiredShape = desiredShapeFor(newPlan)
                runCatching { syncPhysicalLocked(slot, desiredShape) }
            }
        }
        handleToUnhook?.let { runCatching { it.unhook() } }
    }

    private fun syncPhysicalLocked(slot: MemberSlot, desiredShape: PhysicalShape) {
        if (desiredShape == PhysicalShape.SINGLE_SPECIALIZED) {
            val single = slot.entries.single()
            slot.physicalHandle = physicalBridge.install(
                slot.slotId,
                slot.key.executable,
                slot.key.policy,
                single.configure
            )
            slot.shape = PhysicalShape.SINGLE_SPECIALIZED
            return
        }
        if (slot.physicalHandle != null && shapeCovers(slot.shape, desiredShape)) {
            return
        }
        slot.physicalHandle = when (desiredShape) {
            PhysicalShape.MULTI_BEFORE_ONLY -> physicalBridge.install(
                slot.slotId,
                slot.key.executable,
                slot.key.policy
            ) {
                before { dispatchBeforeOnly(slot, this) }
            }
            PhysicalShape.MULTI_AFTER_ONLY -> physicalBridge.install(
                slot.slotId,
                slot.key.executable,
                slot.key.policy
            ) {
                after { dispatchAfterOnly(slot, this) }
            }
            else -> physicalBridge.install(
                slot.slotId,
                slot.key.executable,
                slot.key.policy
            ) {
                before { dispatchAroundBefore(slot, this) }
                after { dispatchAroundAfter(this) }
            }
        }
        slot.shape = desiredShape
    }

    private fun shapeCovers(current: PhysicalShape, desired: PhysicalShape): Boolean = when (current) {
        PhysicalShape.MULTI_AROUND -> desired != PhysicalShape.SINGLE_SPECIALIZED
        PhysicalShape.MULTI_BEFORE_ONLY -> desired == PhysicalShape.MULTI_BEFORE_ONLY
        PhysicalShape.MULTI_AFTER_ONLY -> desired == PhysicalShape.MULTI_AFTER_ONLY
        else -> false
    }

    private fun desiredShapeFor(plan: DispatchPlan): PhysicalShape = when {
        plan.entries.isEmpty() -> PhysicalShape.NONE
        plan.entries.size == 1 -> PhysicalShape.SINGLE_SPECIALIZED
        plan.hasBeforePhase && plan.hasAfterPhase -> PhysicalShape.MULTI_AROUND
        plan.hasBeforePhase -> PhysicalShape.MULTI_BEFORE_ONLY
        else -> PhysicalShape.MULTI_AFTER_ONLY
    }

    private fun buildPlan(entries: List<Entry>): DispatchPlan {
        if (entries.isEmpty()) return EMPTY_PLAN
        val snapshot = entries.toTypedArray()
        var hasBefore = false
        var hasAfter = false
        for (entry in snapshot) {
            if (entry.hasBeforePhase) hasBefore = true
            if (entry.hasAfterPhase) hasAfter = true
        }
        return DispatchPlan(snapshot, hasBefore, hasAfter)
    }

    private fun sortEntriesLocked(entries: MutableList<Entry>) {
        if (entries.size > 1) {
            entries.sortWith(ENTRY_COMPARATOR)
        }
    }

    private fun dispatchBeforeOnly(slot: MemberSlot, param: ModernHookParam) {
        val entries = slot.plan.entries
        val count = entries.size
        if (count == 0) return
        try {
            for (index in 0 until count) {
                val entry = entries[index]
                if (!entry.hasBeforePhase) continue
                param.setActiveExtraScope(index, count)
                if (runBeforeEntry(entry, param)) {
                    break
                }
            }
        } finally {
            param.clearActiveExtraScope()
        }
    }

    private fun dispatchAfterOnly(slot: MemberSlot, param: ModernHookParam) {
        val entries = slot.plan.entries
        val count = entries.size
        if (count == 0) return
        try {
            for (index in count - 1 downTo 0) {
                val entry = entries[index]
                if (!entry.hasAfterPhase) continue
                param.setActiveExtraScope(index, count)
                runAfterEntry(entry, param)
            }
        } finally {
            param.clearActiveExtraScope()
        }
    }

    private fun dispatchAroundBefore(slot: MemberSlot, param: ModernHookParam) {
        val plan = slot.plan
        val entries = plan.entries
        val count = entries.size
        if (count == 0) return
        var enteredMask = 0L
        var enteredOverflow: BooleanArray? = if (count > 64) BooleanArray(count - 64) else null
        var lastEntered = -1
        try {
            for (index in 0 until count) {
                val entry = entries[index]
                param.setActiveExtraScope(index, count)
                if (entry.isConstantReplacement) {
                    param.result = entry.constantResult
                    lastEntered = index
                    break
                }
                val replace = entry.replace
                if (replace != null) {
                    val prevResult = param.result
                    val prevAssigned = param.wasResultAssignedByHook()
                    val prevThrowable = param.throwable
                    val succeeded = runGuarded(entry, param, prevResult, prevAssigned, prevThrowable) {
                        param.result = entry.normalizer(replace(param))
                    }
                    if (succeeded) {
                        lastEntered = index
                        break
                    }
                    continue
                }
                val before = entry.before
                if (before != null) {
                    val prevResult = param.result
                    val prevAssigned = param.wasResultAssignedByHook()
                    val prevThrowable = param.throwable
                    val succeeded = runGuarded(entry, param, prevResult, prevAssigned, prevThrowable) {
                        before(param)
                    }
                    if (!succeeded) {
                        continue
                    }
                    if (index < 64) {
                        enteredMask = enteredMask or (1L shl index)
                    } else {
                        enteredOverflow!![index - 64] = true
                    }
                    lastEntered = index
                    if (param.wasResultAssignedByHook() || param.hasThrowable) {
                        break
                    }
                } else {
                    if (index < 64) {
                        enteredMask = enteredMask or (1L shl index)
                    } else {
                        enteredOverflow!![index - 64] = true
                    }
                    lastEntered = index
                }
            }
        } finally {
            param.clearActiveExtraScope()
        }
        if (plan.hasAfterPhase && lastEntered >= 0) {
            param.coordinatorState = DispatchState(plan, enteredMask, enteredOverflow, lastEntered)
        }
    }

    private fun dispatchAroundAfter(param: ModernHookParam) {
        val state = param.coordinatorState as? DispatchState ?: return
        param.coordinatorState = null
        val entries = state.plan.entries
        val count = entries.size
        try {
            for (index in state.lastEntered downTo 0) {
                if (!state.isEntered(index)) continue
                val entry = entries[index]
                if (!entry.hasAfterPhase) continue
                param.setActiveExtraScope(index, count)
                runAfterEntry(entry, param)
            }
        } finally {
            param.clearActiveExtraScope()
        }
    }

    /** @return true 表示该订阅者已短路（replace/before 写入结果或异常），应立即终止后续 `before`。 */
    private fun runBeforeEntry(entry: Entry, param: ModernHookParam): Boolean {
        if (entry.isConstantReplacement) {
            param.result = entry.constantResult
            return true
        }
        val replace = entry.replace
        if (replace != null) {
            val prevResult = param.result
            val prevAssigned = param.wasResultAssignedByHook()
            val prevThrowable = param.throwable
            return runGuarded(entry, param, prevResult, prevAssigned, prevThrowable) {
                param.result = entry.normalizer(replace(param))
            }
        }
        val before = entry.before ?: return false
        val prevResult = param.result
        val prevAssigned = param.wasResultAssignedByHook()
        val prevThrowable = param.throwable
        val succeeded = runGuarded(entry, param, prevResult, prevAssigned, prevThrowable) {
            before(param)
        }
        return succeeded && (param.wasResultAssignedByHook() || param.hasThrowable)
    }

    private fun runAfterEntry(entry: Entry, param: ModernHookParam) {
        if (entry.isSuccessReplacement) {
            if (!param.hasThrowable) {
                param.result = entry.successResult
            }
            return
        }
        val after = entry.after ?: return
        val prevResult = param.result
        val prevAssigned = param.wasResultAssignedByHook()
        val prevThrowable = param.throwable
        runGuarded(entry, param, prevResult, prevAssigned, prevThrowable) {
            after(param)
        }
    }

    private inline fun runGuarded(
        entry: Entry,
        param: ModernHookParam,
        prevResult: Any?,
        prevAssigned: Boolean,
        prevThrowable: Throwable?,
        body: () -> Unit
    ): Boolean {
        return try {
            body()
            true
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError) throw failure
            if (entry.policy == HookExceptionPolicy.DELIVER_TO_HOST) throw failure
            entry.faultOwner?.let { owner -> runCatching { onFaultOwner(owner) } }
            param.restoreOutcome(prevResult, prevAssigned, prevThrowable)
            false
        }
    }

    /**
     * 复用同一个 [PhysicalHookFrame] 跨越同一次调用的 before/after，且惰性初始化本地 extra Map，
     * 消除原先每次调用 2 个匿名 Frame 对象 + 1 个无条件 HashMap 的堆分配。
     */
    private class ReusableParamFrame(
        private val param: ModernHookParam,
        override val argCount: Int
    ) : PhysicalHookFrame {
        private var afterPhase = false
        private var locals: HashMap<String, Any?>? = null

        fun forAfterPhase() {
            afterPhase = true
        }

        override val thisObject: Any?
            get() = param.thisObject

        override fun argOrNull(index: Int): Any? = param.argOrNull(index)

        override fun setArg(index: Int, value: Any?) {
            if (!afterPhase && index in 0 until argCount) {
                param.setArg(index, value)
            }
        }

        override fun hasResult(): Boolean = param.wasResultAssignedByHook()

        override fun resultOrNull(): Any? = param.result

        override fun setResult(value: Any?) {
            param.result = value
        }

        override val hasFailure: Boolean
            get() = param.hasThrowable

        override fun getExtra(key: String): Any? = locals?.get(key)

        override fun setExtra(key: String, value: Any?) {
            val map = locals ?: HashMap<String, Any?>(2).also { locals = it }
            map[key] = value
        }
    }

    private companion object {
        private const val PLUGIN_FRAME_KEY = "bil.coord.plugin_frame"
        private val EMPTY_ENTRIES = emptyArray<Entry>()
        private val EMPTY_PLAN = DispatchPlan(EMPTY_ENTRIES, hasBeforePhase = false, hasAfterPhase = false)
        private val ENTRY_COMPARATOR = compareByDescending<Entry> { it.priority }.thenBy { it.sequence }

        private fun memberKeyOf(executable: Executable): String {
            val name = if (executable is Constructor<*>) "<init>" else executable.name
            return "${executable.declaringClass.name}#$name"
        }

        private fun slotIdOf(key: SlotKey): String {
            val suffix = if (key.policy == HookExceptionPolicy.DELIVER_TO_HOST) ":deliver" else ""
            return "coord:${memberKeyOf(key.executable)}$suffix"
        }
    }
}

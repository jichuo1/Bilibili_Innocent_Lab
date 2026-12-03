package com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.HostHookCallbackContext
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SandboxedPluginHookRegistrar
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginCapabilityFailureReason
import com.bilab.plugin.api.spi.HookCallbackContext
import com.bilab.plugin.api.spi.HookHandle
import com.bilab.plugin.api.spi.ResolvedMemberRef
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal interface PhysicalHookHandle {
    fun unhook()
}

internal interface PhysicalHookFrame {
    val thisObject: Any?
    val argCount: Int
    fun argOrNull(index: Int): Any?
    fun setArg(index: Int, value: Any?)
    fun hasResult(): Boolean
    fun resultOrNull(): Any?
    fun setResult(value: Any?)
    val hasFailure: Boolean
    fun getExtra(key: String): Any?
    fun setExtra(key: String, value: Any?)
}

internal fun interface PhysicalHookInstaller {
    fun install(
        member: Executable,
        onBefore: (PhysicalHookFrame) -> Unit,
        onAfter: (PhysicalHookFrame) -> Unit
    ): PhysicalHookHandle
}

internal enum class HookSubscriberKind {
    CORE_FEATURE,
    PLUGIN
}

internal data class HookSubscriptionRequest(
    val subscriptionId: String,
    val ownerId: String,
    val kind: HookSubscriberKind,
    val pointId: String,
    val member: Executable,
    val accessMode: PluginCapabilityAccessMode = PluginCapabilityAccessMode.OBSERVE,
    val priority: Int = 0,
    val allowOrderedWriteChain: Boolean = false,
    val securityGate: (() -> Boolean)? = null,
    val onFault: ((Throwable) -> Unit)? = null,
    val onBefore: (HookCallbackContext) -> Unit = {},
    val onAfter: (HookCallbackContext) -> Unit = {}
)

internal sealed interface SharedHookSubscribeResult {
    data class Subscribed(val handle: HookHandle) : SharedHookSubscribeResult
    data class Rejected(
        val reason: PluginCapabilityFailureReason,
        val detail: String
    ) : SharedHookSubscribeResult
}

/**
 * 进程级共享物理 Hook 调度器：
 * - 同一进程内同一 [Executable] 至多挂载一个底层物理 Hook；
 * - 多个 [PluginCapabilityAccessMode.OBSERVE] 观察者可与核心/写入者共存，且观察者任何 `setArg`/`setResult` 修改一律丢弃；
 * - 写入默认单写者，冲突返回 [PluginCapabilityFailureReason.POINT_BUSY]，仅当双方显式声明 `allowOrderedWriteChain` 时按优先级顺序链式执行；
 * - 每次回调前后均评估 `securityGate`：已撤销/失活订阅的迟到修改直接丢弃，插件异常只摘除该订阅，绝不连累核心或同点其他插件。
 */
internal class SharedHookDispatcher(
    private val physicalInstaller: PhysicalHookInstaller
) {
    private class Subscriber(
        val sequence: Long,
        val request: HookSubscriptionRequest,
        val memberRef: ResolvedMemberRef,
        val closed: AtomicBoolean = AtomicBoolean(false),
        val extraKey: String = "bil.shd.ctx.$sequence"
    )

    private class MemberSlot(
        val memberKey: String,
        val subscribers: ArrayList<Subscriber> = ArrayList(),
        var physicalHandle: PhysicalHookHandle? = null
    ) {
        @Volatile
        var snapshot: Array<Subscriber> = EMPTY_SUBSCRIBERS

        fun refreshSnapshotLocked() {
            snapshot = if (subscribers.isEmpty()) EMPTY_SUBSCRIBERS else subscribers.toTypedArray()
        }
    }

    private val lock = Any()
    private val nextSequence = AtomicLong(1L)
    private val slotsByMemberKey = ConcurrentHashMap<String, MemberSlot>()

    fun physicalHookCount(): Int = synchronized(lock) { slotsByMemberKey.size }

    fun subscriberCount(member: Executable): Int = synchronized(lock) {
        slotsByMemberKey[memberKeyOf(member)]?.subscribers?.size ?: 0
    }

    fun subscribe(request: HookSubscriptionRequest): SharedHookSubscribeResult {
        require(request.subscriptionId.isNotBlank()) { "subscriptionId must not be blank" }
        require(request.ownerId.isNotBlank()) { "ownerId must not be blank" }
        val key = memberKeyOf(request.member)
        val memberRef = publicMemberRef(request.member)
        val sub = Subscriber(
            sequence = nextSequence.getAndIncrement(),
            request = request,
            memberRef = memberRef
        )

        var handleToInstallSlot: MemberSlot? = null
        synchronized(lock) {
            val slot = slotsByMemberKey.getOrPut(key) { MemberSlot(key) }
            val conflictReason = checkWriteConflictLocked(slot, request)
            if (conflictReason != null) {
                if (slot.subscribers.isEmpty() && slot.physicalHandle == null) {
                    slotsByMemberKey.remove(key)
                }
                return SharedHookSubscribeResult.Rejected(
                    reason = PluginCapabilityFailureReason.POINT_BUSY,
                    detail = conflictReason
                )
            }
            slot.subscribers += sub
            slot.subscribers.sortWith(compareByDescending<Subscriber> { it.request.priority }.thenBy { it.sequence })
            slot.refreshSnapshotLocked()
            if (slot.physicalHandle == null) {
                handleToInstallSlot = slot
            }
        }

        val slotNeedingHook = handleToInstallSlot
        if (slotNeedingHook != null) {
            val installedHandle = runCatching {
                physicalInstaller.install(
                    member = request.member,
                    onBefore = { frame -> dispatchBefore(slotNeedingHook, key, frame) },
                    onAfter = { frame -> dispatchAfter(slotNeedingHook, key, frame) }
                )
            }.getOrElse { err ->
                synchronized(lock) {
                    slotNeedingHook.subscribers.remove(sub)
                    slotNeedingHook.refreshSnapshotLocked()
                    if (slotNeedingHook.subscribers.isEmpty() && slotNeedingHook.physicalHandle == null) {
                        slotsByMemberKey.remove(key)
                    }
                }
                throw err
            }
            synchronized(lock) {
                if (slotNeedingHook.subscribers.isEmpty()) {
                    slotsByMemberKey.remove(key)
                    runCatching { installedHandle.unhook() }
                    return SharedHookSubscribeResult.Rejected(
                        reason = PluginCapabilityFailureReason.DISABLED,
                        detail = "Subscription closed during installation"
                    )
                }
                if (slotNeedingHook.physicalHandle == null) {
                    slotNeedingHook.physicalHandle = installedHandle
                } else {
                    runCatching { installedHandle.unhook() }
                }
            }
        }

        val handle = object : HookHandle {
            override val hookId: String = request.subscriptionId
            override val isActive: Boolean
                get() = !sub.closed.get() && (request.securityGate?.invoke() ?: true)

            override fun close() {
                removeSubscriber(key, sub)
            }
        }
        return SharedHookSubscribeResult.Subscribed(handle)
    }

    fun unsubscribeOwner(ownerId: String): Int {
        val toUnhook = ArrayList<PhysicalHookHandle>()
        var removedCount = 0
        synchronized(lock) {
            val slotIter = slotsByMemberKey.entries.iterator()
            while (slotIter.hasNext()) {
                val entry = slotIter.next()
                val slot = entry.value
                val subIter = slot.subscribers.iterator()
                while (subIter.hasNext()) {
                    val sub = subIter.next()
                    if (sub.request.ownerId == ownerId) {
                        sub.closed.set(true)
                        subIter.remove()
                        removedCount++
                    }
                }
                if (slot.subscribers.isEmpty()) {
                    slot.refreshSnapshotLocked()
                    slot.physicalHandle?.let(toUnhook::add)
                    slot.physicalHandle = null
                    slotIter.remove()
                } else {
                    slot.refreshSnapshotLocked()
                }
            }
        }
        for (handle in toUnhook) {
            runCatching { handle.unhook() }
        }
        return removedCount
    }

    private fun checkWriteConflictLocked(slot: MemberSlot, incoming: HookSubscriptionRequest): String? {
        if (slot.subscribers.isEmpty()) return null
        val existingExclusive = slot.subscribers.firstOrNull {
            it.request.accessMode == PluginCapabilityAccessMode.EXCLUSIVE
        }
        if (existingExclusive != null) {
            return "Exclusive subscriber '${existingExclusive.request.ownerId}' already owns ${slot.memberKey}"
        }
        if (incoming.accessMode == PluginCapabilityAccessMode.EXCLUSIVE) {
            return "Cannot grant EXCLUSIVE access while ${slot.subscribers.size} subscriber(s) are active on ${slot.memberKey}"
        }
        if (incoming.accessMode == PluginCapabilityAccessMode.OBSERVE) {
            return null
        }
        val existingWriters = slot.subscribers.filter { it.request.accessMode == PluginCapabilityAccessMode.WRITE }
        if (existingWriters.isEmpty()) return null
        if (!incoming.allowOrderedWriteChain || existingWriters.any { !it.request.allowOrderedWriteChain }) {
            return "Single-writer conflict with existing writer '${existingWriters.first().request.ownerId}' on ${slot.memberKey}"
        }
        return null
    }

    private fun dispatchBefore(slot: MemberSlot, memberKey: String, frame: PhysicalHookFrame) {
        val snapshot = slot.snapshot
        if (snapshot.isEmpty()) return
        for (sub in snapshot) {
            if (!isSubPermitted(sub)) continue
            val argCount = frame.argCount
            val argArr = if (argCount == 0) EMPTY_ARGS else Array(argCount) { idx -> frame.argOrNull(idx) }
            val ctx = HostHookCallbackContext(
                member = sub.memberRef,
                thisObject = frame.thisObject,
                args = argArr,
                initialResult = if (frame.hasResult()) frame.resultOrNull() else null,
                initialHasResult = frame.hasResult(),
                hasFailure = frame.hasFailure
            )
            frame.setExtra(sub.extraKey, ctx)
            var callbackOk = true
            try {
                sub.request.onBefore(ctx)
            } catch (err: Throwable) {
                if (err is VirtualMachineError) throw err
                callbackOk = false
                handleSubscriberFault(memberKey, sub, err)
            }
            if (!callbackOk || !isSubPermitted(sub)) {
                // 已异常隔离或中途触发撤销：严禁写入任何参数或返回值篡改。
                continue
            }
            if (sub.request.accessMode != PluginCapabilityAccessMode.OBSERVE) {
                for (i in 0 until argCount) {
                    if (ctx.isArgModified(i)) {
                        frame.setArg(i, argArr[i])
                    }
                }
                if (ctx.wasResultAssignedByHook()) {
                    frame.setResult(ctx.resultOrNull())
                }
            }
        }
    }

    private fun dispatchAfter(slot: MemberSlot, memberKey: String, frame: PhysicalHookFrame) {
        val snapshot = slot.snapshot
        if (snapshot.isEmpty()) return
        for (sub in snapshot) {
            if (!isSubPermitted(sub)) continue
            val existingCtx = frame.getExtra(sub.extraKey) as? HostHookCallbackContext
            val ctx = if (existingCtx != null) {
                existingCtx.syncAfter(frame.resultOrNull(), hasThrowable = frame.hasFailure)
                existingCtx
            } else {
                val argCount = frame.argCount
                val argArr = if (argCount == 0) EMPTY_ARGS else Array(argCount) { idx -> frame.argOrNull(idx) }
                HostHookCallbackContext(
                    member = sub.memberRef,
                    thisObject = frame.thisObject,
                    args = argArr,
                    initialResult = if (frame.hasResult()) frame.resultOrNull() else null,
                    initialHasResult = frame.hasResult(),
                    hasFailure = frame.hasFailure
                )
            }
            var callbackOk = true
            try {
                sub.request.onAfter(ctx)
            } catch (err: Throwable) {
                if (err is VirtualMachineError) throw err
                callbackOk = false
                handleSubscriberFault(memberKey, sub, err)
            }
            if (!callbackOk || !isSubPermitted(sub)) {
                continue
            }
            if (sub.request.accessMode != PluginCapabilityAccessMode.OBSERVE && ctx.wasResultAssignedByHook()) {
                frame.setResult(ctx.resultOrNull())
            }
        }
    }

    private fun handleSubscriberFault(memberKey: String, sub: Subscriber, err: Throwable) {
        if (sub.request.kind == HookSubscriberKind.PLUGIN) {
            removeSubscriber(memberKey, sub)
        }
        runCatching { sub.request.onFault?.invoke(err) }
    }

    private fun removeSubscriber(memberKey: String, sub: Subscriber) {
        if (!sub.closed.compareAndSet(false, true)) return
        var handleToUnhook: PhysicalHookHandle? = null
        synchronized(lock) {
            val slot = slotsByMemberKey[memberKey] ?: return
            slot.subscribers.remove(sub)
            slot.refreshSnapshotLocked()
            if (slot.subscribers.isEmpty()) {
                handleToUnhook = slot.physicalHandle
                slot.physicalHandle = null
                slotsByMemberKey.remove(memberKey)
            }
        }
        handleToUnhook?.let { runCatching { it.unhook() } }
    }

    private fun isSubPermitted(sub: Subscriber): Boolean =
        !sub.closed.get() && (sub.request.securityGate?.invoke() ?: true)

    private fun publicMemberRef(executable: Executable): ResolvedMemberRef = object : ResolvedMemberRef {
        override val ownerClassName: String = executable.declaringClass.name
        override val memberName: String = if (executable is Constructor<*>) "<init>" else executable.name
        override val descriptor: String = SandboxedPluginHookRegistrar.buildDescriptor(executable)
    }

    companion object {
        private val EMPTY_SUBSCRIBERS = emptyArray<Subscriber>()
        private val EMPTY_ARGS = emptyArray<Any?>()

        internal fun memberKeyOf(executable: Executable): String {
            val memberName = if (executable is Constructor<*>) "<init>" else executable.name
            val desc = SandboxedPluginHookRegistrar.buildDescriptor(executable)
            return "${executable.declaringClass.name}#$memberName$desc"
        }
    }
}

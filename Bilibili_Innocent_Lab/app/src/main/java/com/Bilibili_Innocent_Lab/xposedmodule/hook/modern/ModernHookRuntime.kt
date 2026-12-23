// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.modern

import android.util.Log
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModernApiSupport
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.StartupTrace
import io.github.jichuo1.meguviz.hook.api.AfterCallback
import io.github.jichuo1.meguviz.hook.api.ArgsAfterCallback
import io.github.jichuo1.meguviz.hook.api.ArgsBeforeCallback
import io.github.jichuo1.meguviz.hook.api.AroundCallback
import io.github.jichuo1.meguviz.hook.api.BeforeCallback
import io.github.jichuo1.meguviz.hook.api.CallOutcome
import io.github.jichuo1.meguviz.hook.api.ErrorPolicy
import io.github.jichuo1.meguviz.hook.api.HookId
import io.github.jichuo1.meguviz.hook.api.HookInvocation
import io.github.jichuo1.meguviz.hook.api.HookOwner
import io.github.jichuo1.meguviz.hook.api.HookRegistration
import io.github.jichuo1.meguviz.hook.api.HookSpec
import io.github.jichuo1.meguviz.hook.api.InvocationResult
import io.github.jichuo1.meguviz.hook.api.MutableArgsBeforeCallback
import io.github.jichuo1.meguviz.hook.api.MutableArgsInvocation
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import io.github.jichuo1.meguviz.hook.api.ReadArgsInvocation
import io.github.jichuo1.meguviz.hook.api.TargetSpec
import io.github.jichuo1.meguviz.hook.backend.libxposed102.LibXposed102Backend
import io.github.jichuo1.meguviz.hook.backend.libxposed102.LibXposed102Context
import io.github.jichuo1.meguviz.hook.core.HookEnvironment
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

/**
 * 模块侧的 Hook 异常语义；由 [ModernHookRuntime] 映射到 MeguvizHook 的 [ErrorPolicy]，
 * 业务安装器因此不直接持有框架或 SDK 类型。
 */
internal enum class HookExceptionPolicy {
    /**
     * 默认。回调抛出的任何异常由框架捕获并记录，调用**按“没装 Hook”继续**
     * （`FRAMEWORK_PROTECTIVE`，SDK 的 API 102 后端显式映射为 `ExceptionMode.PROTECTIVE`）。
     * 这是宿主稳定性的主要保障：模块回调里的反射失败、结构漂移、NPE 都不会传到宿主栈上。
     */
    PROTECT_HOST,

    /**
     * 回调异常原样传给宿主调用方（`PROPAGATE`，映射为 `ExceptionMode.PASSTHROUGH`）。
     *
     * **只用于“让被 Hook 方法以指定异常结束”这一种诉求**（使用者：屏蔽官方更新，
     * 它必须把宿主自己的 `LatestVersionException` 交回调用方；无痕模式的 ighttp 边界，
     * 被扣下的请求必须以 IOException 结束而不是继续发出）。选它的 Hook 有义务保证
     * 回调体内除了这条**刻意**的异常之外不会逃逸任何东西——因为这里没有框架兜底。
     *
     * 背景：`PROTECTIVE` 的契约是“捕获并按没装 Hook 继续”，所以在该模式下
     * `ModernHookParam.throwable` 永远到不了宿主。这与 2026-08-30 记录的
     * “模块回调异常 vs 传递给宿主的 throwable”是同一个坑在 Modern API 下的新形态。
     */
    DELIVER_TO_HOST;

    val errorPolicy: ErrorPolicy
        get() = when (this) {
            PROTECT_HOST -> ErrorPolicy.FRAMEWORK_PROTECTIVE
            DELIVER_TO_HOST -> ErrorPolicy.PROPAGATE
        }

    /** 不经 SDK、直接走框架拦截器的构造器 Hook 使用的同一语义。 */
    val frameworkMode: XposedInterface.ExceptionMode
        get() = when (this) {
            PROTECT_HOST -> XposedInterface.ExceptionMode.PROTECTIVE
            DELIVER_TO_HOST -> XposedInterface.ExceptionMode.PASSTHROUGH
        }
}

/** 已安装 Hook 的收回句柄；一次性观察者（如漫游缓存的类加载观察）用它在完成后卸载。 */
internal class ModernHookHandle internal constructor(close: () -> Unit) {
    private val pendingClose = AtomicReference<(() -> Unit)?>(close)

    fun unhook() {
        pendingClose.getAndSet(null)?.invoke()
    }
}

/** 功能回调由谁调度；两者语义相同，差别只在每次调用的开销。 */
internal enum class HookDispatchEngine {
    /** 直接走框架的拦截器，沿用迁移前的 before/after 控制流。 */
    DIRECT,

    /** 走 MeguvizHook 的调度器（API 102 后端）。 */
    SDK
}

/**
 * 把项目既有 before/after/replace 语义映射到 MeguvizHook（API 102 后端）。
 *
 * 该层只兼容项目实际使用的最小 DSL，不模拟 Legacy XposedBridge，也不允许回调保存框架或 SDK 的借用调用。
 * 业务安装器看到的仍是 [ModernMemberHookCreator]。登记、身份、原子替换、异常模式映射、收回句柄
 * 与故障归因始终由本层负责；只有**回调的调度**可以在两个引擎之间选择（[HookDispatchEngine]）：
 *
 * - 常量替换走 SDK 的常量通道，安装期校验常量类型；
 * - 构造器总是走直接引擎：SDK 约定 `HookInvocation.thisObject()` 对构造器恒为 `null`，而本模块的
 *   构造器 Hook 要读取正在构造的对象（构造后登记、补写字段）；
 * - 其余回调默认走直接引擎。1.2.0 在小米 13 Pro 的同一 ART 测试链上，after 读参数的中位
 *   耗时为直接引擎 956 ns、SDK 2673 ns；before 写参数为 1031 ns、3180 ns。
 *   更新依赖后用 ModernHookFacadeBenchmarkInstrumentedTest 复测调度形状，宿主帧时间需单独测量。
 */
internal class ModernHookRuntime(
    private val module: XposedInterface,
    private val callbackEngine: HookDispatchEngine = HookDispatchEngine.DIRECT
) {
    private class HostIdentity(val processName: String, val classLoader: ClassLoader)
    private sealed class Installed(val policy: HookExceptionPolicy) {
        abstract fun activate(previous: Installed?)
        abstract fun close()
    }

    private class InstalledSdk(
        policy: HookExceptionPolicy, private val environment: HookEnvironment, private val spec: HookSpec
    ) : Installed(policy) {
        private lateinit var registration: HookRegistration

        override fun activate(previous: Installed?) {
            val receipt = if (previous is InstalledSdk) environment.replace(spec) else environment.install(spec)
            check(receipt.isInstalled) { "Hook ${spec.id()} was not installed: ${receipt.status()} (${receipt.message()})" }
            registration = receipt.registration() ?: checkNotNull((previous as? InstalledSdk)?.registration) {
                "Hook ${spec.id()} reported ${receipt.status()} without a registration"
            }
        }

        override fun close() {
            registration.close()
        }
    }

    private class InstalledDirect(
        policy: HookExceptionPolicy, private val module: XposedInterface,
        private val executable: Executable, private val hooker: XposedInterface.Hooker
    ) : Installed(policy) {
        private lateinit var handle: XposedInterface.HookHandle

        override fun activate(previous: Installed?) {
            handle = if (previous is InstalledDirect) previous.handle.replaceHook(hooker)
                else module.hook(executable).setExceptionMode(policy.frameworkMode).intercept(hooker)
        }

        override fun close() {
            handle.unhook()
        }
    }

    private val lock = Any()
    private var host: HostIdentity? = null
    private var environment: HookEnvironment? = null
    private val installed = HashMap<HookId, Installed>()
    private var faultBridge: HookFaultBridge? = null
    private val externalFaultOwners = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * 宿主进程与类加载器必须早于第一次安装登记：SDK 的计划把它们作为身份固定下来。
     * 环境一旦创建就不再接受更换，晚到的登记只会留下一条日志。
     */
    fun attachHost(processName: String, hostClassLoader: ClassLoader) {
        synchronized(lock) {
            if (environment != null) {
                log("[BIL] 宿主身份晚于首次安装登记，沿用已创建的 Hook 环境(process=$processName)")
                return
            }
            host = HostIdentity(processName, hostClassLoader)
        }
    }

    private fun faults(): HookFaultBridge =
        faultBridge ?: HookFaultBridge(host?.processName ?: "unknown").also { faultBridge = it }

    /** 登记由协调器隔离的原生功能回调故障；只记功能 ID，不持有异常或宿主对象。 */
    fun noteFeatureFault(featureId: String) {
        if (featureId.isNotEmpty() && externalFaultOwners.size < MAX_EXTERNAL_FAULT_OWNERS) {
            externalFaultOwners.add(featureId)
        }
    }

    /**
     * 取走逃出功能回调的异常并按功能回调 [report]（每个功能一次）。
     * 在诊断快照的读取线程上调用；没有任何受守护的 Hook 时是空操作。
     */
    fun drainFaults(report: (String) -> Unit): Int {
        var handled = 0
        val reported = HashSet<String>()
        val bridge = synchronized(lock) { faultBridge }
        if (bridge != null) {
            handled += bridge.drain { owner ->
                if (reported.add(owner)) report(owner)
            }
        }
        val iterator = externalFaultOwners.iterator()
        while (iterator.hasNext()) {
            val owner = iterator.next()
            iterator.remove()
            handled++
            if (reported.add(owner)) runCatching { report(owner) }
        }
        return handled
    }

    private fun environment(): HookEnvironment {
        environment?.let { return it }
        val identity = host ?: HostIdentity("unknown", ModernHookRuntime::class.java.classLoader!!)
        val backend = LibXposed102Backend(module, LibXposed102Context(identity.processName, identity.classLoader, CODE_EPOCH))
        return HookEnvironment.create(backend).also { environment = it }
    }

    fun install(
        id: String,
        executable: Executable,
        exceptionPolicy: HookExceptionPolicy = HookExceptionPolicy.PROTECT_HOST,
        block: ModernMemberHookCreator.() -> Unit
    ): ModernHookHandle {
        return StartupTrace.measure("registration") {
            validateTarget(executable)
            installMeasured(id, executable, exceptionPolicy, ModernMemberHookCreator(executable).apply(block))
        }
    }

    internal fun install(
        id: String,
        executable: Executable,
        exceptionPolicy: HookExceptionPolicy,
        configuration: ModernMemberHookCreator
    ): ModernHookHandle = StartupTrace.measure("registration") {
        validateTarget(executable)
        installMeasured(id, executable, exceptionPolicy, configuration)
    }

    private fun validateTarget(executable: Executable) {
        check(module.apiVersion >= ModernApiSupport.MIN_API) { "Modern API 102 or newer is required" }
        require(!Modifier.isAbstract(executable.modifiers)) { "Cannot hook abstract executable: $executable" }
    }

    private fun installMeasured(
        id: String,
        executable: Executable,
        exceptionPolicy: HookExceptionPolicy,
        creator: ModernMemberHookCreator
    ): ModernHookHandle {
        val hookId = ModernHookIds.of(id, executable)
        // 只有保护模式的功能 Hook 才登记归属：DELIVER_TO_HOST 的异常是刻意交给宿主的，不是故障。
        val owner = creator.faultOwner?.takeIf { exceptionPolicy == HookExceptionPolicy.PROTECT_HOST }
        return synchronized(lock) {
            val bridge = if (owner != null) faults() else null
            val next = if (creator.usesDirectChain(callbackEngine)) {
                val onFault: ((Throwable) -> Unit)? = bridge?.let { { _ -> it.noteEscaped(hookId) } }
                InstalledDirect(exceptionPolicy, module, executable, creator.buildDirectHooker(onFault))
            } else {
                val spec = creator.toSpec(hookId, exceptionPolicy.errorPolicy, bridge)
                InstalledSdk(exceptionPolicy, environment(), spec)
            }
            val previous = installed[hookId]
            val detachFirst = previous?.takeIf { it.javaClass != next.javaClass || it.policy != next.policy }
            // The backend can replace in-place only within the same engine and exception mode.
            detachFirst?.close()
            try {
                next.activate(if (detachFirst == null) previous else null)
            } catch (failure: Throwable) {
                if (detachFirst != null) {
                    try {
                        // Keep the old logical handle valid, including for an eventual explicit unhook.
                        detachFirst.activate(null)
                    } catch (restoreFailure: Throwable) {
                        installed.remove(hookId)
                        faultBridge?.unbind(hookId)
                        if (restoreFailure !== failure) failure.addSuppressed(restoreFailure)
                    }
                }
                throw failure
            }
            installed[hookId] = next
            if (owner != null) bridge?.bind(hookId, owner) else faultBridge?.unbind(hookId)
            ModernHookHandle {
                synchronized(lock) {
                    if (installed[hookId] === next) {
                        next.close()
                        installed.remove(hookId)
                        faultBridge?.unbind(hookId)
                    }
                }
            }
        }
    }

    fun install(
        id: String,
        executable: Executable,
        callback: ModernMethodHook
    ): ModernHookHandle = install(id, executable) {
        before { callback.beforeHookedMethod(this) }
        after { callback.afterHookedMethod(this) }
    }

    fun log(message: String, throwable: Throwable? = null) {
        if (throwable == null) {
            module.log(Log.INFO, LOG_TAG, message)
        } else {
            module.log(Log.ERROR, LOG_TAG, message, throwable)
        }
    }

    private companion object {
        const val LOG_TAG = "BilibiliInnocentLab"

        /** 本代模块代码的代次；热重载接管后由新代使用更大的值。 */
        const val CODE_EPOCH = 1L
        const val MAX_EXTERNAL_FAULT_OWNERS = 256
    }
}

/**
 * SDK 的逻辑 ID 只允许 `[A-Za-z0-9._:/-]` 且不超过 128 字符，并且在一个环境内全局唯一；
 * 本模块原先的身份是“框架里的（可执行体，ID）”，ID 里还有带空格和尖括号的签名文本。
 * 这里把二者合成一个稳定、可读前缀加摘要的 SDK ID。
 */
internal object ModernHookIds {
    private const val PREFIX = "bil:"
    private const val READABLE_MAX = 64
    private const val HASH_BYTES = 10
    private val HEX_DIGITS = "0123456789abcdef".toCharArray()

    fun of(id: String, executable: Executable): HookId {
        val digest = MessageDigest.getInstance("SHA-256")
        fun add(text: String) {
            digest.update(text.toByteArray(Charsets.UTF_8))
            digest.update(0)
        }
        add(id)
        add(executable.declaringClass.name)
        val loader = executable.declaringClass.classLoader
        if (loader != null && loader !== ModernHookIds::class.java.classLoader) {
            add("cl:${System.identityHashCode(loader)}")
        }
        add(executable.name)
        for (type in executable.parameterTypes) add(type.name)
        if (executable is Method) add(executable.returnType.name)
        val digestBytes = digest.digest()
        val readablePart = readable(id)
        val sb = StringBuilder(PREFIX.length + readablePart.length + 1 + HASH_BYTES * 2)
        sb.append(PREFIX).append(readablePart).append(':')
        val count = minOf(HASH_BYTES, digestBytes.size)
        for (i in 0 until count) {
            val byte = digestBytes[i].toInt() and 0xff
            sb.append(HEX_DIGITS[byte ushr 4])
            sb.append(HEX_DIGITS[byte and 0x0f])
        }
        return HookId.of(sb.toString())
    }

    private fun readable(id: String): String {
        val builder = StringBuilder(minOf(id.length, READABLE_MAX))
        for (char in id) {
            if (builder.length == READABLE_MAX) break
            builder.append(if (allowed(char)) char else '_')
        }
        return builder.toString()
    }

    private fun allowed(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' ||
        c == '.' || c == '_' || c == '-' || c == ':' || c == '/'
}

/** 迁移复杂双阶段回调时使用的窄适配器；参数仍是 API 102 独立快照。 */
internal abstract class ModernMethodHook {
    open fun beforeHookedMethod(param: ModernHookParam) = Unit
    open fun afterHookedMethod(param: ModernHookParam) = Unit
}

internal class ModernHookParam private constructor(
    val method: Executable,
    val instance: Any?,
    private val originalArgs: List<Any?>?,
    initialArgs: Array<Any?>?,
    private val source: ReadArgsInvocation?,
    private val chain: XposedInterface.Chain? = null,
    private val chainParamCount: Int = 0
) {
    internal constructor(method: Executable, instance: Any?, args: Array<Any?>) :
        this(method, instance, null, args, null)

    internal constructor(method: Executable, instance: Any?, args: List<Any?>) :
        this(method, instance, args, null, null)

    /** SDK 借用调用：参数按需读取，回调结束后不得再访问本对象的参数。 */
    internal constructor(method: Executable, instance: Any?, invocation: ReadArgsInvocation) :
        this(method, instance, null, null, invocation)

    /** 无参数访问形状（NO_ARGS）：按需返回空数组或 null，不触发底层参数视图校验。 */
    internal constructor(method: Executable, instance: Any?) :
        this(method, instance, null, null, null)

    /** 直接链按需参数视图：仅在访问 .args 时才物化私有数组，argOrNull 直读 chain.getArg。 */
    internal constructor(
        method: Executable,
        instance: Any?,
        chain: XposedInterface.Chain,
        paramCount: Int
    ) : this(method, instance, null, null, null, chain, paramCount)

    private var argumentCopy: Array<Any?>? = initialArgs
    private var initialArgumentSnapshot: Array<Any?>? = initialArgs?.clone()
    private var guardArguments = false
    private var argumentCheckpoint: ArgumentCheckpoint? = null
    internal var argsMutated: Boolean = false
        private set
    private var extras: HashMap<String, Any?>? = null
    private var activeExtraSlot: Int = -1
    private var activeExtraSlotCount: Int = 0
    private var scopedExtras: Array<HashMap<String, Any?>?>? = null
    internal var coordinatorState: Any? = null

    /** 兼容既有数组读写；第一次访问才取私有副本，同次 before/after 共享它。 */
    val args: Array<Any?>
        get() {
            val current = argumentCopy
            if (guardArguments) {
                val checkpoint = argumentCheckpoint ?: ArgumentCheckpoint().also { argumentCheckpoint = it }
                checkpoint.capture(current, argsMutated)
            }
            return current ?: copyArguments().also { argumentCopy = it }
        }

    /** 同一物理槽中，只有逻辑回调借出可变参数时才为该回调保存检查点。 */
    internal fun beginArgumentGuard() {
        guardArguments = true
    }

    internal fun finishArgumentGuard(committed: Boolean) {
        guardArguments = false
        val checkpoint = argumentCheckpoint ?: return
        if (!checkpoint.captured) return
        if (!committed) {
            argumentCopy = checkpoint.restore()
            argsMutated = checkpoint.wasMutated
        }
        checkpoint.release()
    }

    private class ArgumentCheckpoint {
        var captured = false
            private set
        var wasMutated = false
            private set
        private var previous: Array<Any?>? = null
        private var buffer: Array<Any?>? = null

        fun capture(current: Array<Any?>?, mutated: Boolean) {
            if (captured) return
            if (current != null) {
                val saved = buffer?.takeIf { it.size == current.size }
                    ?: arrayOfNulls<Any?>(current.size).also { buffer = it }
                current.copyInto(saved)
            }
            previous = current
            wasMutated = mutated
            captured = true
        }

        fun restore(): Array<Any?>? = previous?.also { buffer?.copyInto(it) }

        fun release() {
            captured = false
            previous = null
        }
    }

    fun setArg(index: Int, value: Any?) {
        val target = args
        if (index in target.indices) {
            target[index] = value
            argsMutated = true
        }
    }

    internal fun markArgsMutated() {
        argsMutated = true
    }

    internal fun hasArgsMutated(): Boolean {
        if (argsMutated) return true
        val copy = argumentCopy ?: return false
        val baseline = initialArgumentSnapshot
        if (baseline != null) {
            for (index in copy.indices) {
                if (copy[index] !== baseline[index]) {
                    argsMutated = true
                    return true
                }
            }
            return false
        }
        val activeChain = chain
        if (activeChain != null) {
            for (index in copy.indices) {
                val original = if (index < chainParamCount) {
                    try {
                        activeChain.getArg(index)
                    } catch (_: IndexOutOfBoundsException) {
                        null
                    }
                } else {
                    null
                }
                if (copy[index] !== original) {
                    argsMutated = true
                    return true
                }
            }
            return false
        }
        val invocation = source
        if (invocation != null) {
            for (index in copy.indices) {
                if (index < invocation.argumentCount() && copy[index] !== invocation.getArgument(index)) {
                    argsMutated = true
                    return true
                }
            }
            return false
        }
        return false
    }

    private fun copyArguments(): Array<Any?> {
        val invocation = source
        if (invocation != null) {
            return Array(invocation.argumentCount()) { invocation.getArgument(it) }
        }
        val activeChain = chain
        if (activeChain != null) {
            if (chainParamCount <= 0) return emptyArray()
            return try {
                Array(chainParamCount) { activeChain.getArg(it) }
            } catch (_: IndexOutOfBoundsException) {
                activeChain.args.toTypedArray()
            }
        }
        return originalArgs?.toTypedArray() ?: emptyArray()
    }

    /** 只读热点不触发数组复制；若已通过 args 修改参数，则读取修改后的值（包括 null）。 */
    fun argOrNull(index: Int): Any? {
        val copy = argumentCopy
        if (copy != null) return copy.getOrNull(index)
        val invocation = source
        if (invocation != null) {
            return if (index in 0 until invocation.argumentCount()) invocation.getArgument(index) else null
        }
        val activeChain = chain
        if (activeChain != null) {
            return if (index in 0 until chainParamCount) {
                try {
                    activeChain.getArg(index)
                } catch (_: IndexOutOfBoundsException) {
                    null
                }
            } else {
                null
            }
        }
        return originalArgs?.getOrNull(index)
    }

    internal fun copiedArgsOrNull(): Array<Any?>? = argumentCopy

    /** 只把真正改动过的参数槽写回下游；SDK 逐槽按声明类型校验。 */
    internal fun writeArgumentsTo(invocation: MutableArgsInvocation) {
        if (!argsMutated && argumentCopy == null) return
        val copy = argumentCopy ?: return
        for (index in copy.indices) {
            if (copy[index] !== invocation.getArgument(index)) {
                argsMutated = true
                invocation.setArgument(index, copy[index])
            }
        }
    }

    val thisObject: Any?
        get() = instance

    private var resultValue: Any? = null
    private var resultAssignedByHook = false
    private var throwableValue: Throwable? = null

    var result: Any?
        get() = resultValue
        set(value) {
            resultValue = value
            throwableValue = null
            resultAssignedByHook = true
        }

    var throwable: Throwable?
        get() = throwableValue
        set(value) {
            throwableValue = value
            if (value != null) resultAssignedByHook = false
        }

    val hasThrowable: Boolean
        get() = throwableValue != null

    internal fun setActiveExtraScope(slotIndex: Int, slotCount: Int) {
        activeExtraSlot = slotIndex
        activeExtraSlotCount = slotCount
    }

    internal fun clearActiveExtraScope() {
        activeExtraSlot = -1
        activeExtraSlotCount = 0
    }

    fun setObjectExtra(key: String, value: Any?) {
        val slot = activeExtraSlot
        if (slot < 0) {
            val values = extras ?: HashMap<String, Any?>().also { extras = it }
            values[key] = value
            return
        }
        val table = scopedExtras ?: arrayOfNulls<HashMap<String, Any?>>(maxOf(activeExtraSlotCount, slot + 1))
            .also { scopedExtras = it }
        val values = table[slot] ?: HashMap<String, Any?>().also { table[slot] = it }
        values[key] = value
    }

    fun getObjectExtra(key: String): Any? {
        val slot = activeExtraSlot
        if (slot < 0) return extras?.get(key)
        val table = scopedExtras ?: return null
        return if (slot in table.indices) table[slot]?.get(key) else null
    }

    internal fun assignOriginal(value: Any?) {
        resultValue = value
        throwableValue = null
        resultAssignedByHook = false
    }

    internal fun assignOriginalFailure(value: Throwable) {
        resultValue = null
        throwableValue = value
        resultAssignedByHook = false
    }

    internal fun restoreOutcome(value: Any?, assignedByHook: Boolean, failure: Throwable?) {
        resultValue = value
        resultAssignedByHook = assignedByHook
        throwableValue = failure
    }

    internal fun wasResultAssignedByHook(): Boolean = resultAssignedByHook
}

internal class ModernMemberHookCreator(
    private val executable: Executable
) {
    private val parameterCount: Int = executable.parameterCount
    private val returnsNothing: Boolean =
        executable is Constructor<*> || (executable as? Method)?.returnType == Void.TYPE
    private var beforeCallback: (ModernHookParam.() -> Unit)? = null
    private var beforeAccess: ParameterAccess? = null
    private var afterCallback: (ModernHookParam.() -> Unit)? = null
    private var afterAccess: ParameterAccess? = null
    private var replacement: (ModernHookParam.() -> Any?)? = null
    private var replaceAccess: ParameterAccess? = null
    private var constantReplacement = false
    private var constantResult: Any? = null
    private var successReplacement = false
    private var successResult: Any? = null

    /**
     * 回调里逃出的异常归属哪个功能；由功能安装器的受限注册器设置，未设置则不做归因。
     * 只是登记归属，不改变任何 Hook 语义。
     */
    internal var faultOwner: String? = null

    internal val declaredBefore: (ModernHookParam.() -> Unit)? get() = beforeCallback
    internal val declaredAfter: (ModernHookParam.() -> Unit)? get() = afterCallback
    internal val declaredReplacement: (ModernHookParam.() -> Any?)? get() = replacement
    internal val isConstantReplacement: Boolean get() = constantReplacement
    internal val declaredConstantResult: Any? get() = constantResult
    internal val isSuccessReplacement: Boolean get() = successReplacement
    internal val declaredSuccessResult: Any? get() = successResult
    internal fun normalizeResult(value: Any?): Any? = normalizeReplacement(value)

    fun before(callback: ModernHookParam.() -> Unit) {
        check(replacement == null && !successReplacement) { "before and replacement cannot be combined" }
        beforeAccess = null
        beforeCallback = callback
    }

    fun before(access: ParameterAccess, callback: ModernHookParam.() -> Unit) {
        require(
            access == ParameterAccess.NO_ARGS ||
                access == ParameterAccess.READ_ARGS_VIEW ||
                access == ParameterAccess.MUTABLE_ARGS
        ) { "Unsupported before parameter access: $access" }
        check(replacement == null && !successReplacement) { "before and replacement cannot be combined" }
        beforeAccess = access
        beforeCallback = callback
    }

    fun after(callback: ModernHookParam.() -> Unit) {
        check(replacement == null && !successReplacement) { "after and replacement cannot be combined" }
        afterAccess = null
        afterCallback = callback
    }

    fun after(access: ParameterAccess, callback: ModernHookParam.() -> Unit) {
        require(access == ParameterAccess.NO_ARGS || access == ParameterAccess.READ_ARGS_VIEW) {
            "Unsupported after parameter access: $access"
        }
        check(replacement == null && !successReplacement) { "after and replacement cannot be combined" }
        afterAccess = access
        afterCallback = callback
    }

    fun replaceAny(callback: ModernHookParam.() -> Any?) {
        check(beforeCallback == null && afterCallback == null) {
            "replacement cannot be combined with before/after"
        }
        replaceAccess = null
        replacement = callback
        constantResult = null
        constantReplacement = false
        successResult = null
        successReplacement = false
    }

    fun replaceAny(access: ParameterAccess, callback: ModernHookParam.() -> Any?) {
        require(access == ParameterAccess.NO_ARGS || access == ParameterAccess.READ_ARGS_VIEW) {
            "Unsupported replacement parameter access: $access"
        }
        check(beforeCallback == null && afterCallback == null) {
            "replacement cannot be combined with before/after"
        }
        replaceAccess = access
        replacement = callback
        constantResult = null
        constantReplacement = false
        successResult = null
        successReplacement = false
    }

    fun replaceTo(value: Any?) {
        replaceAny { value }
        constantResult = value
        constantReplacement = true
    }

    fun replaceResultOnSuccess(value: Any?) {
        check(beforeCallback == null && afterCallback == null) {
            "success replacement cannot be combined with before/after"
        }
        replacement = null
        replaceAccess = null
        constantResult = null
        constantReplacement = false
        successResult = value
        successReplacement = true
    }

    fun replaceToTrue() = replaceTo(true)

    fun replaceToFalse() = replaceTo(false)

    /** 跳过原方法并按返回类型给出安全零值。 */
    fun intercept() = replaceTo(defaultReturnValue(executable))

    /** 常量与成功结果替换总是走 SDK 通道；构造器的接收者只在框架链上可见；其余按引擎选择（见 [ModernHookRuntime]）。 */
    internal fun usesDirectChain(engine: HookDispatchEngine): Boolean =
        !constantReplacement && !successReplacement &&
            (executable is Constructor<*> || engine == HookDispatchEngine.DIRECT)

    /** 按安装期已确定的回调形状构建特化的直接链拦截器，消除运行期分支与无用异常包装。 */
    internal fun buildDirectHooker(onFault: ((Throwable) -> Unit)? = null): XposedInterface.Hooker {
        val before = beforeCallback
        val after = afterCallback
        val replace = replacement
        return when {
            constantReplacement -> XposedInterface.Hooker { constantResult }
            successReplacement -> XposedInterface.Hooker { chain ->
                chain.proceed()
                successResult
            }
            replace != null -> XposedInterface.Hooker { chain -> runReplace(chain, replace, onFault) }
            before != null && after != null -> XposedInterface.Hooker { chain ->
                runAround(chain, before, after, onFault)
            }
            before != null -> XposedInterface.Hooker { chain -> runBeforeOnly(chain, before, onFault) }
            after != null -> XposedInterface.Hooker { chain -> runAfterOnly(chain, after, onFault) }
            else -> XposedInterface.Hooker { chain -> chain.proceed() }
        }
    }

    /** 迁移前的 before/after/replace 控制流，直接引擎测试入口使用；语义上等价于 SDK 路径的 around。 */
    internal fun interceptChain(chain: XposedInterface.Chain, onFault: ((Throwable) -> Unit)? = null): Any? {
        if (constantReplacement) return constantResult
        if (successReplacement) {
            chain.proceed()
            return successResult
        }
        val replace = replacement
        if (replace != null) return runReplace(chain, replace, onFault)
        val before = beforeCallback
        val after = afterCallback
        return when {
            before != null && after != null -> runAround(chain, before, after, onFault)
            before != null -> runBeforeOnly(chain, before, onFault)
            after != null -> runAfterOnly(chain, after, onFault)
            else -> chain.proceed()
        }
    }

    private fun runReplace(
        chain: XposedInterface.Chain,
        replace: ModernHookParam.() -> Any?,
        onFault: ((Throwable) -> Unit)?
    ): Any? {
        val param = ModernHookParam(executable, chain.thisObject, chain, parameterCount)
        return normalizeReplacement(guarded(onFault) { replace(param) })
    }

    private fun runAround(
        chain: XposedInterface.Chain,
        before: ModernHookParam.() -> Unit,
        after: ModernHookParam.() -> Unit,
        onFault: ((Throwable) -> Unit)?
    ): Any? {
        val param = ModernHookParam(executable, chain.thisObject, chain, parameterCount)
        guarded(onFault) { before(param) }
        if (!param.wasResultAssignedByHook() && !param.hasThrowable) {
            try {
                val proceedArgs = if (param.hasArgsMutated()) param.copiedArgsOrNull() else null
                param.assignOriginal(if (proceedArgs == null) chain.proceed() else chain.proceed(proceedArgs))
            } catch (failure: Throwable) {
                param.assignOriginalFailure(failure)
            }
        }
        guarded(onFault) { after(param) }
        param.throwable?.let { throw it }
        return param.result
    }

    private fun runBeforeOnly(
        chain: XposedInterface.Chain,
        before: ModernHookParam.() -> Unit,
        onFault: ((Throwable) -> Unit)?
    ): Any? {
        val param = ModernHookParam(executable, chain.thisObject, chain, parameterCount)
        guarded(onFault) { before(param) }
        param.throwable?.let { throw it }
        if (param.wasResultAssignedByHook()) return param.result
        val proceedArgs = if (param.hasArgsMutated()) param.copiedArgsOrNull() else null
        return if (proceedArgs == null) chain.proceed() else chain.proceed(proceedArgs)
    }

    private fun runAfterOnly(
        chain: XposedInterface.Chain,
        after: ModernHookParam.() -> Unit,
        onFault: ((Throwable) -> Unit)?
    ): Any? {
        val param = ModernHookParam(executable, chain.thisObject, chain, parameterCount)
        try {
            param.assignOriginal(chain.proceed())
        } catch (failure: Throwable) {
            param.assignOriginalFailure(failure)
        }
        guarded(onFault) { after(param) }
        param.throwable?.let { throw it }
        return param.result
    }

    /** 只拦截**回调**抛出的异常；原方法的异常在回调之外处理，不会被误记为功能故障。 */
    private inline fun <T> guarded(noinline onFault: ((Throwable) -> Unit)?, body: () -> T): T {
        if (onFault == null) return body()
        try {
            return body()
        } catch (failure: Throwable) {
            if (failure !is VirtualMachineError) onFault(failure)
            throw failure
        }
    }

    /**
     * 按 DSL 结构选定 SDK 形状（安装期一次决定，热路径不再判断）：
     * - 常量替换：SDK 常量通道，不读参数、不跑回调；
     * - 成功结果替换：SDK 成功结果通道，下游照常执行、无异常时直接返回固定值；
     * - 仅 `replaceAny`：零参或显式 `NO_ARGS` 走 `NO_ARGS`，否则经 `beforeArgs` 只读参数视图；
     * - 仅 `after`：零参或显式 `NO_ARGS` 走 `NO_ARGS`，否则经 `afterArgs` 只读参数视图；
     * - 仅 `before`：零参或显式 `NO_ARGS` 走 `NO_ARGS`，显式 `READ_ARGS_VIEW` 走 `beforeArgs`，默认走 `beforeMutableArgs`；
     * - `before` 与 `after` 同在：around，两阶段共享同一份参数、结果与额外值。
     */
    internal fun toSpec(id: HookId, policy: ErrorPolicy, faults: HookFaultBridge? = null): HookSpec {
        val builder = HookSpec.Builder(id, OWNER, TargetSpec.ofMember(executable)).errorPolicy(policy)
        // PROTECT_HOST 下 `throwable` 从来到不了宿主：它在回调尾部作为异常抛出，由框架的保护模式吞掉。
        // 只有 DELIVER_TO_HOST 才把它作为显式结果交给调用方。
        val deliver = policy == ErrorPolicy.PROPAGATE
        // 受守护的回调只多一层 try/catch；归属在安装时就绑定，热路径不查表。
        fun guardBefore(callback: BeforeCallback) = faults?.guard(callback) ?: callback
        fun guardBeforeArgs(callback: ArgsBeforeCallback) = faults?.guardBeforeArgs(callback) ?: callback
        fun guardMutableArgs(callback: MutableArgsBeforeCallback) = faults?.guardMutableArgs(callback) ?: callback
        fun guardAfter(callback: AfterCallback) = faults?.guard(callback) ?: callback
        fun guardAfterArgs(callback: ArgsAfterCallback) = faults?.guardAfterArgs(callback) ?: callback
        fun guardAround(callback: AroundCallback) = faults?.guard(callback) ?: callback
        val before = beforeCallback
        val after = afterCallback
        val replace = replacement
        when {
            constantReplacement -> builder.replaceConstant(constantResult)
            successReplacement -> builder.replaceResultOnSuccess(successResult)
            replace != null -> {
                val access = if (parameterCount == 0 || replaceAccess == ParameterAccess.NO_ARGS) {
                    ParameterAccess.NO_ARGS
                } else {
                    ParameterAccess.READ_ARGS_VIEW
                }
                if (access == ParameterAccess.NO_ARGS) {
                    builder.access(ParameterAccess.NO_ARGS).before(guardBefore(BeforeCallback { invocation ->
                        val param = ModernHookParam(invocation.target(), invocation.thisObject())
                        invocation.setEarlyResult(normalizeReplacement(replace(param)))
                    }))
                } else {
                    builder.beforeArgs(guardBeforeArgs(ArgsBeforeCallback { invocation ->
                        val param = ModernHookParam(invocation.target(), invocation.thisObject(), invocation)
                        invocation.setEarlyResult(normalizeReplacement(replace(param)))
                    }))
                }
            }
            before != null && after != null -> builder.around(guardAround(aroundCallback(before, after, deliver)))
            before != null -> {
                val access = if (parameterCount == 0) ParameterAccess.NO_ARGS else beforeAccess ?: ParameterAccess.MUTABLE_ARGS
                when (access) {
                    ParameterAccess.NO_ARGS -> builder.access(ParameterAccess.NO_ARGS)
                        .before(guardBefore(beforeOnlyNoArgsCallback(before, deliver)))
                    ParameterAccess.READ_ARGS_VIEW ->
                        builder.beforeArgs(guardBeforeArgs(beforeOnlyReadArgsCallback(before, deliver)))
                    else ->
                        builder.beforeMutableArgs(guardMutableArgs(beforeOnlyMutableCallback(before, deliver)))
                }
            }
            after != null -> {
                val access = if (parameterCount == 0 || afterAccess == ParameterAccess.NO_ARGS) {
                    ParameterAccess.NO_ARGS
                } else {
                    ParameterAccess.READ_ARGS_VIEW
                }
                if (access == ParameterAccess.NO_ARGS) {
                    builder.access(ParameterAccess.NO_ARGS)
                        .after(guardAfter(afterOnlyNoArgsCallback(after, deliver)))
                } else {
                    builder.afterArgs(guardAfterArgs(afterOnlyReadArgsCallback(after, deliver)))
                }
            }
            // 没有任何回调：保留一条空安装，让命中证据与安装计数不变。
            else -> builder.access(ParameterAccess.NO_ARGS).before(BeforeCallback { })
        }
        return builder.build()
    }

    private fun beforeOnlyNoArgsCallback(before: ModernHookParam.() -> Unit, deliver: Boolean) = BeforeCallback { invocation ->
        finishBeforeOnly(invocation, ModernHookParam(invocation.target(), invocation.thisObject()), before, deliver)
    }

    private fun beforeOnlyReadArgsCallback(before: ModernHookParam.() -> Unit, deliver: Boolean) = ArgsBeforeCallback { invocation ->
        finishBeforeOnly(invocation, ModernHookParam(invocation.target(), invocation.thisObject(), invocation), before, deliver)
    }

    private fun beforeOnlyMutableCallback(before: ModernHookParam.() -> Unit, deliver: Boolean) = MutableArgsBeforeCallback { arguments ->
        val param = ModernHookParam(arguments.target(), arguments.thisObject(), arguments)
        if (!finishBeforeOnly(arguments, param, before, deliver)) {
            param.writeArgumentsTo(arguments)
        }
    }

    private fun finishBeforeOnly(
        invocation: HookInvocation,
        param: ModernHookParam,
        before: ModernHookParam.() -> Unit,
        deliver: Boolean
    ): Boolean {
        before(param)
        val failure = param.throwable
        return when {
            failure != null -> {
                if (deliver) invocation.setEarlyThrowable(failure) else throw failure
                true
            }
            param.wasResultAssignedByHook() -> {
                invocation.setEarlyResult(param.result)
                true
            }
            else -> false
        }
    }

    private fun afterOnlyNoArgsCallback(after: ModernHookParam.() -> Unit, deliver: Boolean) = AfterCallback { invocation, outcome ->
        finishAfterOnly(ModernHookParam(invocation.target(), invocation.thisObject()), after, outcome, deliver)
    }

    private fun afterOnlyReadArgsCallback(after: ModernHookParam.() -> Unit, deliver: Boolean) = ArgsAfterCallback { invocation, outcome ->
        finishAfterOnly(ModernHookParam(invocation.target(), invocation.thisObject(), invocation), after, outcome, deliver)
    }

    private fun finishAfterOnly(
        param: ModernHookParam,
        after: ModernHookParam.() -> Unit,
        outcome: InvocationResult,
        deliver: Boolean
    ) {
        val originalFailure = if (outcome.hasThrown()) outcome.throwable else null
        if (originalFailure != null) param.assignOriginalFailure(originalFailure) else param.assignOriginal(outcome.result)
        after(param)
        val failure = param.throwable
        when {
            failure != null -> if (failure !== originalFailure) {
                if (deliver) outcome.setThrowable(failure) else throw failure
            }
            // 原方法失败后 after 清掉了异常：按 BIL 既有语义以当前结果返回。
            param.wasResultAssignedByHook() || originalFailure != null -> outcome.setResult(param.result)
        }
    }

    private fun aroundCallback(
        before: ModernHookParam.() -> Unit,
        after: ModernHookParam.() -> Unit,
        deliver: Boolean
    ) = AroundCallback { invocation ->
        val param = ModernHookParam(invocation.target(), invocation.thisObject(), invocation)
        before(param)
        var originalFailure: Throwable? = null
        if (!param.wasResultAssignedByHook() && !param.hasThrowable) {
            param.writeArgumentsTo(invocation)
            val outcome = invocation.proceed()
            if (outcome.state() == CallOutcome.State.THREW) {
                originalFailure = outcome.throwable()
                param.assignOriginalFailure(originalFailure)
            } else {
                param.assignOriginal(outcome.value())
            }
        }
        after(param)
        val failure = param.throwable
        when {
            failure != null -> if (failure !== originalFailure) {
                if (deliver) invocation.setEarlyThrowable(failure) else throw failure
            }
            // 提前结果、after 赋值或清除原异常之后，都以当前结果为准；其余情形沿用下游结果。
            originalFailure != null || param.wasResultAssignedByHook() -> invocation.setEarlyResult(param.result)
        }
    }

    /** 构造器与 void 方法没有返回值：Kotlin 的 Unit 之类的占位值不能当结果交给 SDK 校验。 */
    private fun normalizeReplacement(value: Any?): Any? = if (returnsNothing) null else value

    private fun defaultReturnValue(executable: Executable): Any? {
        val type = (executable as? Method)?.returnType ?: return null
        return when (type) {
            java.lang.Boolean.TYPE -> false
            java.lang.Byte.TYPE -> 0.toByte()
            java.lang.Character.TYPE -> 0.toChar()
            java.lang.Short.TYPE -> 0.toShort()
            java.lang.Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            java.lang.Float.TYPE -> 0f
            java.lang.Double.TYPE -> 0.0
            else -> null
        }
    }

    private companion object {
        val OWNER: HookOwner = HookOwner.of("bil")
    }
}
